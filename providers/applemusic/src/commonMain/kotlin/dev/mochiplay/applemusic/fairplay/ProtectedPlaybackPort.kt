package dev.mochiplay.applemusic.fairplay

/**
 * Bridge contract connecting a resolved Apple Music stream to an authorized platform DRM player
 * (for example, Android Media3 Widevine/ClearKey/DrmSessionManager, iOS AVPlayer FPS, or a
 * host-provided MusicKit playback adapter).
 */
interface ProtectedPlaybackPort {
    val supportedKeySystems: Set<String>

    fun canHandle(dispatch: FairPlayDispatchResult): Boolean =
        dispatch.keySystem in supportedKeySystems

    suspend fun prepare(
        dispatch: FairPlayDispatchResult,
        licenseCallback: FairPlayLicenseCallback,
    ): PreparedProtectedStream
}

data class PreparedProtectedStream(
    val streamUrl: String,
    val mimeType: String = "application/x-mpegURL",
    val headers: Map<String, String> = emptyMap(),
    val licenseUrl: String? = null,
    val keySystem: String = ContentKeyDescriptor.KEY_SYSTEM_FPS,
    val drmSessionTag: String? = null,
    val release: () -> Unit = {},
)

/**
 * Registry of authorized FairPlay / DRM backends and playback ports.
 * Host apps register their official library once at startup.
 */
class FairPlayRegistry(
    var engine: FairPlayEngine = UnconfiguredFairPlayEngine,
    var leaseStore: FairPlayLeaseStore = InMemoryFairPlayLeaseStore(),
    var playbackPort: ProtectedPlaybackPort? = null,
) {
    val isReady: Boolean get() = engine.isConfigured()
    val capabilities: FairPlayCapabilities get() = engine.capabilities

    fun reset() {
        engine.close()
        engine = UnconfiguredFairPlayEngine
        playbackPort = null
    }
}
