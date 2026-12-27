package dev.mochiplay.applemusic.amcore

import dev.mochiplay.applemusic.ampapi.AmpClient
import dev.mochiplay.applemusic.classic.ClassicAssetPort
import dev.mochiplay.applemusic.classic.PortedClassicAssetPort
import dev.mochiplay.applemusic.fairplay.FairPlayLeaseStore
import dev.mochiplay.applemusic.fairplay.FairPlayProtectedPlaybackPort
import dev.mochiplay.applemusic.fairplay.FairPlayRegistry
import dev.mochiplay.applemusic.fairplay.InMemoryFairPlayLeaseStore
import dev.mochiplay.applemusic.fairplay.PortedFairPlayEngine
import dev.mochiplay.applemusic.fairplay.ProtectedPlaybackPort
import dev.mochiplay.applemusic.fairplay.StoreFairPlayClient
import dev.mochiplay.applemusic.fairplay.installPortedFairPlay
import dev.mochiplay.applemusic.fairplay.storeBackedFairPlayEngine
import dev.mochiplay.applemusic.playback.HintStore

/**
 * Creates an [AmCoreClient] with the ported FairPlay engine/playback port already registered in
 * `client.fairPlay` and the ported classic asset port supplied as `client.classic`.
 */
fun portedAmCoreClient(
    accountId: String,
    storefront: String,
    amp: AmpClient,
    fairPlayEngine: PortedFairPlayEngine,
    classic: ClassicAssetPort = PortedClassicAssetPort(),
    hints: HintStore = HintStore(),
    m3u8Cache: M3u8Cache = M3u8Cache(),
    playbackPort: ProtectedPlaybackPort = FairPlayProtectedPlaybackPort(),
    leaseStore: FairPlayLeaseStore = InMemoryFairPlayLeaseStore(),
): AmCoreClient {
    val registry = FairPlayRegistry()
        .installPortedFairPlay(fairPlayEngine, playbackPort, leaseStore)
    return AmCoreClient(
        accountId = accountId,
        storefront = storefront,
        amp = amp,
        fairPlay = registry,
        classic = classic,
        hints = hints,
        m3u8Cache = m3u8Cache,
    )
}

/** Registers the ported FairPlay engine and playback port on an existing client's registry. */
fun AmCoreClient.registerPortedFairPlay(
    engine: PortedFairPlayEngine,
    playbackPort: ProtectedPlaybackPort = FairPlayProtectedPlaybackPort(),
    leaseStore: FairPlayLeaseStore = InMemoryFairPlayLeaseStore(),
): AmCoreClient {
    fairPlay.installPortedFairPlay(engine, playbackPort, leaseStore)
    return this
}

/**
 * End-to-end Store-backed assembly: the concrete [StoreFairPlayClient] provides certificate,
 * license, dispatch, renewal, and Classic asset transport; this factory registers the resulting
 * [PortedFairPlayEngine] in `client.fairPlay` and the Store-backed classic port in
 * `client.classic`. No network request is made until one of the returned client's DRM operations
 * is invoked.
 */
fun storeBackedAmCoreClient(
    accountId: String,
    storefront: String,
    amp: AmpClient,
    client: StoreFairPlayClient,
    classic: ClassicAssetPort = storeBackedClassicAssetPort(client),
    hints: HintStore = HintStore(),
    m3u8Cache: M3u8Cache = M3u8Cache(),
    playbackPort: ProtectedPlaybackPort = FairPlayProtectedPlaybackPort(),
    leaseStore: FairPlayLeaseStore? = client.leaseStore,
): AmCoreClient = portedAmCoreClient(
    accountId = accountId,
    storefront = storefront,
    amp = amp,
    fairPlayEngine = storeBackedFairPlayEngine(client),
    classic = classic,
    hints = hints,
    m3u8Cache = m3u8Cache,
    playbackPort = playbackPort,
    leaseStore = leaseStore ?: InMemoryFairPlayLeaseStore(),
)
