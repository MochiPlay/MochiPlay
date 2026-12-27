package dev.mochiplay.applemusic.classic

import dev.mochiplay.applemusic.amcore.ClassicDispatch

/**
 * Classic asset port backed by the ported Classic key derivation and asset ordering code.
 *
 * Assets come either from a static catalog or from a host-provided callback (for example a Store
 * subPlaybackDispatch exchange). The port never performs network I/O by itself, so it is safe to
 * use with synthetic or caller-supplied dispatch data in tests.
 *
 * [seedContext] is the dispatching account's [ClassicSeedContext]; when assets carry sinf2 data
 * rather than pre-derived `trackKeys`, [dispatch] pairs them with this context so that
 * [ClassicDispatch.deriveKeys] resolves track keys against the exact account that issued them.
 */
class PortedClassicAssetPort(
    private val dispatchProvider: (suspend (adamId: String, accountId: String) -> List<ClassicAsset>)? = null,
    val seedContext: ClassicSeedContext? = null,
    private val assetsByAdamId: Map<String, List<ClassicAsset>> = emptyMap(),
    /**
     * Optional full-dispatch loader backed by a concrete Store exchange. It has priority over
     * [dispatchProvider]/[assetsByAdamId] and preserves the network dispatch's masterUrl/title
     * and account-bound [seedContext] on [dispatch].
     */
    private val dispatchLoader: (suspend (adamId: String, accountId: String) -> ClassicDispatch)? = null,
) : ClassicAssetPort {

    override fun isConfigured(): Boolean =
        dispatchLoader != null || dispatchProvider != null || assetsByAdamId.isNotEmpty()

    private suspend fun assetsFor(adamId: String, accountId: String): List<ClassicAsset> {
        dispatchLoader?.let { return it(adamId, accountId).Assets() }
        dispatchProvider?.let { return it(adamId, accountId) }
        return assetsByAdamId[adamId].orEmpty()
    }

    /** Loads the assets and bundles them with this port's account-bound Classic seed context. */
    suspend fun dispatch(adamId: String, accountId: String = ""): ClassicDispatch {
        val id = adamId.trim()
        if (id.isEmpty()) throw ClassicException("amcore: empty adamID")
        dispatchLoader?.let { return it(id, accountId) }
        val assets = assetsFor(id, accountId)
        if (assets.isEmpty()) throw NoClassicAssetsException(id)
        return ClassicDispatch(
            masterUrl = "",
            title = "",
            accountId = accountId,
            assets = assets,
            seedCtx = seedContext,
        )
    }

    override suspend fun listAssets(adamId: String, accountId: String): List<ClassicAssetInfo> {
        if (!isConfigured()) return emptyList()
        return assetsFor(adamId.trim(), accountId).map(::toInfo)
    }

    override suspend fun selectAudioAsset(adamId: String, maxBitrate: Int, accountId: String): ClassicAssetInfo? {
        if (!isConfigured()) return null
        val audio = assetsFor(adamId.trim(), accountId).filter { it.isAudio() }
        if (audio.isEmpty()) return null
        val ordered = try {
            orderClassicAudioAssets(audio, maxBitrate)
        } catch (_: NoAudioAssetsException) {
            return null
        } catch (_: BitRateLimitException) {
            return null
        }
        return ordered.firstOrNull()?.let(::toInfo)
    }

    private fun toInfo(asset: ClassicAsset): ClassicAssetInfo {
        val description = try {
            describeClassicAsset(asset)
        } catch (_: Exception) {
            null
        }
        return ClassicAssetInfo(
            id = (asset.metadata["adamId"] ?: asset.metadata["id"] ?: asset.flavor.ifEmpty { asset.url }).toString(),
            title = asset.title(),
            url = asset.url,
            codec = (asset.metadata["codec"] ?: asset.metadata["audioCodec"] ?: asset.flavor.ifEmpty { asset.kind }).toString(),
            bitrate = asset.bitRate(),
            sampleRate = asset.sampleRate(),
            bitDepth = numericMetadata(asset, "bitDepth"),
            durationMs = asset.durationMS().toLong(),
            sizeBytes = asset.fileSize,
            md5 = asset.md5,
            isVideo = asset.isVideo(),
            isProtected = asset.hasKeyMaterial(),
            qualityTier = description?.qualityTier ?: asset.qualityTier(),
            trackKinds = description?.tracks ?: asset.trackKinds(),
        )
    }

    private fun numericMetadata(asset: ClassicAsset, key: String): Int {
        val value = asset.metadata[key] ?: return 0
        return when (value) {
            is Number -> value.toInt()
            is String -> value.trim().toIntOrNull() ?: 0
            else -> 0
        }
    }
}

/** Reports that a dispatch for [adamId] contained no Classic assets. */
class NoClassicAssetsException(val adamId: String) :
    ClassicException("amcore: no Classic assets returned for adamID $adamId")
