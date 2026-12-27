package dev.mochiplay.applemusic.amcore

import dev.mochiplay.applemusic.classic.ClassicAsset
import dev.mochiplay.applemusic.classic.ClassicException
import dev.mochiplay.applemusic.classic.ClassicSeedContext
import dev.mochiplay.applemusic.classic.NoClassicAssetsException
import dev.mochiplay.applemusic.classic.PortedClassicAssetPort
import dev.mochiplay.applemusic.fairplay.StoreDispatchResult
import dev.mochiplay.applemusic.fairplay.StoreFairPlayClient

/**
 * Concrete Store-backed Classic source. It reuses [StoreFairPlayClient.dispatchTrack] (the same
 * signed subPlaybackDispatch exchange) to obtain Classic non-fragmented assets and the
 * subscription key bag, and binds account fields into [seedContext] when possible.
 *
 * Cold start follows the Go `Client.ClassicDispatch` flow: request a bootstrap sbsync when no
 * account material/fallback seed exists, and retry once with bootstrap if the first non-bootstrap
 * dispatch did not bind account fields.
 */
class StoreClassicSource(
    val client: StoreFairPlayClient,
    val seedContext: ClassicSeedContext = client.classicSeedContext,
    val cdnHeaders: Map<String, String> = client.cdnHeaders(),
) {
    private suspend fun dispatchOnce(id: String, bootstrap: Boolean): StoreDispatchResult {
        val res = client.dispatchTrack(id, bootstrap)
        val bag = res.subKeyBag
        if (bag != null && bag.isNotEmpty() && !seedContext.hasAccountMaterial()) {
            client.bindClassicSeedContext(seedContext, bag, res.sbsyncPacket)
        }
        return res
    }

    /** Dispatches Classic assets for [adamId] through the signed Store exchange. */
    suspend fun dispatch(adamId: String, accountId: String = ""): ClassicDispatch {
        val id = adamId.trim()
        if (id.isEmpty()) throw ClassicException("amcore: empty adamID")
        val needBoot = !seedContext.hasAccountMaterial() && seedContext.fallbackSeed() == null
        var res = dispatchOnce(id, needBoot)
        if (res.classicAssets.isEmpty()) throw NoClassicAssetsException(id)
        if (!needBoot && !seedContext.hasAccountMaterial() && seedContext.fallbackSeed() == null) {
            val bootRes = dispatchOnce(id, true)
            if (bootRes.classicAssets.isNotEmpty()) {
                res = bootRes.copy(
                    masterUrl = bootRes.masterUrl.ifEmpty { res.masterUrl },
                    title = bootRes.title.ifEmpty { res.title },
                )
            }
        }
        return ClassicDispatch(
            masterUrl = res.masterUrl,
            title = res.title,
            accountId = accountId,
            cdnHeaders = cdnHeaders,
            assets = res.classicAssets,
            seedCtx = seedContext,
        )
    }

    /** Returns a [PortedClassicAssetPort] whose asset listing/selection/dispatch uses this source. */
    fun port(): PortedClassicAssetPort = PortedClassicAssetPort(
        seedContext = seedContext,
        dispatchLoader = { adamId, accountId -> dispatch(adamId, accountId) },
    )

    companion object {
        /** Classic-only asset list for a dispatch (no network beyond the signed dispatch request). */
        fun assetsOf(result: StoreDispatchResult): List<ClassicAsset> = result.classicAssets
    }
}

/** Creates a concrete Store-backed Classic source sharing the client's bound seed context by default. */
fun storeBackedClassicSource(
    client: StoreFairPlayClient,
    seedContext: ClassicSeedContext = client.classicSeedContext,
    cdnHeaders: Map<String, String> = client.cdnHeaders(),
): StoreClassicSource = StoreClassicSource(client, seedContext, cdnHeaders)

/** Returns a network-backed [PortedClassicAssetPort] using the client's signed Store dispatch. */
fun storeBackedClassicAssetPort(
    client: StoreFairPlayClient,
    seedContext: ClassicSeedContext = client.classicSeedContext,
): PortedClassicAssetPort = StoreClassicSource(client, seedContext).port()

/** Convenience one-shot network-backed [ClassicDispatch] helper. */
suspend fun storeBackedClassicDispatch(
    client: StoreFairPlayClient,
    adamId: String,
    accountId: String = "",
    seedContext: ClassicSeedContext = client.classicSeedContext,
): ClassicDispatch = StoreClassicSource(client, seedContext).dispatch(adamId, accountId)
