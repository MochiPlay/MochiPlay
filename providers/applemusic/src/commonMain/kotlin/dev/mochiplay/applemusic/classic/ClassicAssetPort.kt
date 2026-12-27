package dev.mochiplay.applemusic.classic

import kotlinx.serialization.Serializable

@Serializable
data class ClassicAssetInfo(
    val id: String,
    val title: String = "",
    val url: String = "",
    val codec: String = "",
    val bitrate: Int = 0,
    val sampleRate: Int = 0,
    val bitDepth: Int = 0,
    val durationMs: Long = 0L,
    val sizeBytes: Long = 0L,
    val md5: String = "",
    val isVideo: Boolean = false,
    val isProtected: Boolean = true,
    val qualityTier: String = "",
    val trackKinds: List<String> = emptyList(),
)

/**
 * Pluggable interface for resolving Classic/store assets.
 *
 * The JVM source set provides [PortedClassicAssetPort], backed by the ported Classic key
 * derivation/ordering code, and `ClassicDispatch` for account-bound per-track key derivation.
 * Asset transport (static catalog or callback) is supplied by the host.
 */
interface ClassicAssetPort {
    fun isConfigured(): Boolean
    suspend fun listAssets(adamId: String, accountId: String = ""): List<ClassicAssetInfo>
    suspend fun selectAudioAsset(adamId: String, maxBitrate: Int = 0, accountId: String = ""): ClassicAssetInfo?
}

object UnconfiguredClassicAssetPort : ClassicAssetPort {
    override fun isConfigured(): Boolean = false
    override suspend fun listAssets(adamId: String, accountId: String): List<ClassicAssetInfo> = emptyList()
    override suspend fun selectAudioAsset(adamId: String, maxBitrate: Int, accountId: String): ClassicAssetInfo? = null
}
