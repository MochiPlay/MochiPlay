package dev.mochiplay.applemusic.playback

import dev.mochiplay.applemusic.fairplay.FairPlayErrorCode
import dev.mochiplay.applemusic.fairplay.FairPlayException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

@Serializable
enum class QualityTier {
    EFFICIENT,
    HIGH,
    LOSSLESS,
    HI_RES_LOSSLESS,
    DOLBY_ATMOS,
    ORIGINAL,
}

@Serializable
data class QualityPolicy(
    val preferred: QualityTier = QualityTier.LOSSLESS,
    val allowAtmos: Boolean = true,
    val allowHiRes: Boolean = true,
    val strict: Boolean = false,
)

@Serializable
data class AudioHints(
    val lossless: Boolean? = null,
    val hiResLossless: Boolean? = null,
    val dolbyAtmos: Boolean? = null,
    val dolbyAudio: Boolean? = null,
    val digitalMaster: Boolean? = null,
) {
    /** Merges non-null traits from [other] without erasing previously discovered hints. */
    fun merge(other: AudioHints): AudioHints = AudioHints(
        lossless = other.lossless ?: lossless,
        hiResLossless = other.hiResLossless ?: hiResLossless,
        dolbyAtmos = other.dolbyAtmos ?: dolbyAtmos,
        dolbyAudio = other.dolbyAudio ?: dolbyAudio,
        digitalMaster = other.digitalMaster ?: digitalMaster,
    )
}

@Serializable
data class PlaybackScope(
    val accountId: String = "",
    val storefront: String = "us",
    val language: String = "",
)

@Serializable
data class ResolvedStream(
    val adamId: String,
    val url: String,
    val isHls: Boolean = false,
    val isPreview: Boolean = false,
    val isProtected: Boolean = false,
    val codec: String = "",
    val sampleRate: Int = 0,
    val bitDepth: Int = 0,
    val bitrate: Int = 0,
    val quality: QualityTier = QualityTier.HIGH,
    val atmos: Boolean = false,
    val durationMs: Long = 0L,
    val headers: Map<String, String> = emptyMap(),
)

@Serializable
data class DiagnosticReport(
    val code: String,
    val message: String,
    val retryable: Boolean = false,
    val retryAfterSeconds: Long? = null,
)

/** Translates typed errors into user-facing diagnostics (`playback/diagnostic.go`). */
fun diagnose(error: Throwable): DiagnosticReport = when (error) {
    is FairPlayException -> DiagnosticReport(
        code = error.code.name,
        message = error.message,
        retryable = error.code == FairPlayErrorCode.NETWORK_ERROR,
        retryAfterSeconds = error.retryAfterSeconds,
    )
    is dev.mochiplay.applemusic.internal.http.AmHttpException -> DiagnosticReport(
        code = "HTTP_${error.statusCode}",
        message = error.message,
        retryable = !error.nonRetryable && (error.statusCode == 429 || error.statusCode >= 500 || error.statusCode == 0),
        retryAfterSeconds = error.retryAfterSeconds,
    )
    else -> DiagnosticReport(
        code = error::class.simpleName ?: "ERROR",
        message = error.message ?: "Unknown playback error",
        retryable = false,
    )
}

/** Storefront-scoped audio trait hint cache (`playback/hints.go`). */
class HintStore {
    private val lock = Mutex()
    private val map = mutableMapOf<String, AudioHints>()

    private fun key(storefront: String, adamId: String) = "${storefront.lowercase()}:$adamId"

    suspend fun get(storefront: String, adamId: String): AudioHints? = lock.withLock {
        map[key(storefront, adamId)]
    }

    suspend fun record(storefront: String, adamId: String, hints: AudioHints) = lock.withLock {
        val k = key(storefront, adamId)
        val prev = map[k]
        map[k] = if (prev == null) hints else prev.merge(hints)
    }

    suspend fun clear() = lock.withLock { map.clear() }
}
