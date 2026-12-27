package dev.mochiplay.applemusic.fairplay
import dev.mochiplay.applemusic.internal.platform.amSynchronized
import dev.mochiplay.applemusic.internal.platform.AmLock

/**
 * Pluggable interface for an officially authorized FairPlay / DRM license runtime
 * (e.g. MusicKit, AVContentKeySession, or a platform DRM provider).
 *
 * This common API stays platform-neutral. The JVM source set supplies the ported pure-Kotlin/JCA
 * implementation `PortedFairPlayEngine` (SPC/SPC-v3, CKC unwrapping, sample decryption) and
 * `FairPlayProtectedPlaybackPort`; callers install them through `FairPlayRegistry`.
 * [UnconfiguredFairPlayEngine] remains the explicit placeholder when no engine is installed.
 */
interface FairPlayEngine {
    val capabilities: FairPlayCapabilities

    /** Reports whether an authorized runtime is configured and ready for the active account. */
    fun isConfigured(): Boolean

    /** Fetches or returns the FPS application certificate for authorized license negotiation. */
    suspend fun fetchCertificate(accountId: String = "", forceRefresh: Boolean = false): FairPlayCertificate

    /** Asks the authorized DRM runtime to create an opaque SPC challenge for a content key. */
    suspend fun createSpcChallenge(
        descriptor: ContentKeyDescriptor,
        certificate: FairPlayCertificate,
    ): SpcChallenge

    /** Exchanges an SPC challenge with the authorized license server for an opaque CKC response. */
    suspend fun acquireLicense(
        descriptor: ContentKeyDescriptor,
        challenge: SpcChallenge,
        accountId: String = "",
        storefront: String = "",
    ): CkcResponse

    /** Resolves an authorized protected playback dispatch (playlist URL + license metadata). */
    suspend fun dispatch(request: FairPlayDispatchRequest): FairPlayDispatchResult

    /** Renews an expiring lease if supported by the authorized backend. */
    suspend fun renewLicense(info: FairPlayLicenseInfo): FairPlayLicenseInfo

    /** Releases or revokes cached licenses for a single track or entire account. */
    suspend fun releaseLicenses(accountId: String, adamId: String? = null)

    /** Releases runtime resources. */
    fun close() {}
}

/**
 * Optional host-provided session-scoped license callback used by HLS/playback pipelines
 * (for example, feeding an ExoPlayer/Media3 DrmSessionManager or MusicKit player).
 */
interface FairPlayLicenseCallback {
    suspend fun onCertificateRequest(keySystem: String): ByteArray
    suspend fun onLicenseRequest(
        descriptor: ContentKeyDescriptor,
        challengePayload: ByteArray,
    ): CkcResponse
}

/**
 * Optional metadata store interface for tracking active authorized lease info
 * (never stores unwrapped plaintext content keys).
 */
interface FairPlayLeaseStore {
    suspend fun get(accountId: String, keyUri: String): FairPlayLicenseInfo?
    suspend fun put(info: FairPlayLicenseInfo)
    suspend fun remove(accountId: String, keyUri: String)
    suspend fun clearAccount(accountId: String)
}

/**
 * In-memory lease metadata store tracking authorized license expirations and renewal windows.
 */
class InMemoryFairPlayLeaseStore : FairPlayLeaseStore {
    private val lock = AmLock()
    private val entries = LinkedHashMap<String, FairPlayLicenseInfo>()

    private fun key(accountId: String, keyUri: String): String = "$accountId\u0000$keyUri"

    override suspend fun get(accountId: String, keyUri: String): FairPlayLicenseInfo? =
        amSynchronized(lock) { entries[key(accountId, keyUri)] }

    override suspend fun put(info: FairPlayLicenseInfo) {
        amSynchronized(lock) { entries[key(info.accountId, info.keyUri)] = info }
    }

    override suspend fun remove(accountId: String, keyUri: String) {
        amSynchronized(lock) { entries.remove(key(accountId, keyUri)) }
    }

    override suspend fun clearAccount(accountId: String) {
        val prefix = "$accountId\u0000"
        amSynchronized(lock) {
            entries.keys.removeAll { it.startsWith(prefix) }
        }
    }
}

/**
 * Default placeholder engine installed when no authorized FairPlay / DRM library is configured.
 * Allows the SDK and Provider to compile and operate in full catalog/library/lyrics/preview mode,
 * and surfaces a clean, typed [FairPlayErrorCode.NOT_CONFIGURED] error when protected playback
 * is requested.
 */
object UnconfiguredFairPlayEngine : FairPlayEngine {
    override val capabilities: FairPlayCapabilities = FairPlayCapabilities()

    override fun isConfigured(): Boolean = false

    private fun notConfigured(): Nothing = throw FairPlayException(
        code = FairPlayErrorCode.NOT_CONFIGURED,
        message = "No authorized FairPlay/DRM engine is configured. Plug in an official FairPlayEngine implementation to enable protected playback.",
    )

    override suspend fun fetchCertificate(accountId: String, forceRefresh: Boolean): FairPlayCertificate =
        notConfigured()

    override suspend fun createSpcChallenge(
        descriptor: ContentKeyDescriptor,
        certificate: FairPlayCertificate,
    ): SpcChallenge = notConfigured()

    override suspend fun acquireLicense(
        descriptor: ContentKeyDescriptor,
        challenge: SpcChallenge,
        accountId: String,
        storefront: String,
    ): CkcResponse = notConfigured()

    override suspend fun dispatch(request: FairPlayDispatchRequest): FairPlayDispatchResult =
        notConfigured()

    override suspend fun renewLicense(info: FairPlayLicenseInfo): FairPlayLicenseInfo =
        notConfigured()

    override suspend fun releaseLicenses(accountId: String, adamId: String?) {
        // No-op when unconfigured.
    }
}
