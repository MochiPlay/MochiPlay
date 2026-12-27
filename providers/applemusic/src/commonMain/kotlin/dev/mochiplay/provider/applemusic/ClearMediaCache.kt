package dev.mochiplay.provider.applemusic

import dev.mochiplay.applemusic.internal.platform.AmFile
import dev.mochiplay.applemusic.internal.platform.amLogError
import dev.mochiplay.applemusic.internal.platform.amNanoTime
import dev.mochiplay.applemusic.internal.platform.ConcurrentMap
import dev.mochiplay.applemusic.internal.platform.AmByteArrayInputStream
import dev.mochiplay.applemusic.internal.platform.AmFileOutputStream
import dev.mochiplay.applemusic.internal.platform.AmInputStream
import dev.mochiplay.applemusic.internal.platform.use

import dev.mochiplay.applemusic.amcore.AmCoreClient
import dev.mochiplay.applemusic.classic.ClassicAsset
import dev.mochiplay.applemusic.classic.ClassicException
import dev.mochiplay.applemusic.classic.DecryptStreamOptions
import dev.mochiplay.applemusic.classic.NoClassicAssetsException
import dev.mochiplay.applemusic.classic.PortedClassicAssetPort
import dev.mochiplay.applemusic.classic.TrackKey
import dev.mochiplay.applemusic.classic.decryptMp4Stream
import dev.mochiplay.applemusic.fairplay.FairPlayErrorCode
import dev.mochiplay.applemusic.fairplay.FairPlayException
import dev.mochiplay.applemusic.internal.http.AmHttpClient
import dev.mochiplay.applemusic.internal.http.AmRequest
import dev.mochiplay.applemusic.internal.http.AmResponse
import dev.mochiplay.applemusic.internal.http.RequestOptions
import dev.mochiplay.provider.AudioVariant
import dev.mochiplay.provider.Quality
import dev.mochiplay.provider.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred

/**
 * Turns a Store Classic FairPlay asset into a clear, playable MP4/M4A file.
 *
 * The Store dispatch (`subPlaybackDispatch`) returns per-track encrypted `.m4p` assets together
 * with the account-bound subscription key bag. [PortedClassicAssetPort] derives the per-track
 * AES-128 key/IV from the account's Classic seed context; the encrypted asset is streamed from
 * the CDN, decrypted sample-by-sample into an app-private cache and only then exposed to the
 * host player as a `file:` URI. Protected bytes are never written to the cache or returned.
 */
internal class ClearMediaCache(
    private val http: AmHttpClient,
    private val rootDir: AmFile,
) {
    private val inflight = ConcurrentMap<String, CompletableDeferred<AmFile>>()
    private val hlsLossless = HlsLosslessMaterializer(http, rootDir)

    /** Removes every decrypted file cached for a signed-out account. */
    fun clearAccount(accountId: String) {
        val dir = AmFile(rootDir, safeName(accountId.ifBlank { "account" }))
        if (dir.exists()) dir.deleteRecursively()
    }

    suspend fun materialize(client: AmCoreClient, track: Track, variant: AudioVariant?): AmFile {
        val port = client.classic as? PortedClassicAssetPort
            ?: throw FairPlayException(
                FairPlayErrorCode.NOT_CONFIGURED,
                "The Store-backed Classic asset port is not registered for this account.",
            )
        if (!port.isConfigured()) throw FairPlayException(
            FairPlayErrorCode.NOT_CONFIGURED,
            "Protected FairPlay playback is not configured for this account.",
        )
        if (track.video) throw FairPlayException(
            FairPlayErrorCode.UNSUPPORTED_KEY_SYSTEM,
            "Protected video playback is not supported by this build.",
        )
        if (track.live) throw FairPlayException(
            FairPlayErrorCode.UNSUPPORTED_KEY_SYSTEM,
            "Live radio FairPlay playback is not supported by this build.",
        )
        // Prefer FairPlay Streaming HLS ALAC (Lossless / Hi-Res Lossless) when requested or default.
        try {
            val hlsFile = hlsLossless.materialize(client, track, variant)
            if (hlsFile != null) return hlsFile
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            amLogError("HlsLosslessMaterializer fell back to Classic for ${track.id}: ${e::class.simpleName}: ${e.message}")
        }
        val dispatch = try {
            port.dispatch(track.id, client.accountId)
        } catch (e: NoClassicAssetsException) {
            throw FairPlayException(
                FairPlayErrorCode.NOT_CONFIGURED,
                "This track is offered only as a FairPlay Streaming HLS rendition; no Classic asset was returned.",
                cause = e,
            )
        }
        val audio = dispatch.Assets().filter { it.isAudio() && it.url.isNotBlank() && it.hasKeyMaterial() }
        if (audio.isEmpty()) throw FairPlayException(
            FairPlayErrorCode.NOT_CONFIGURED,
            "This track has no decryptable FairPlay Classic audio asset.",
        )
        val quality = variant?.format?.quality
        val ordered: List<ClassicAsset> = if (quality == Quality.EFFICIENT) {
            audio.sortedWith(
                compareBy<ClassicAsset> { it.bitRate().takeIf { b -> b > 0 } ?: Int.MAX_VALUE }
                    .thenByDescending { it.fileSize },
            )
        } else {
            audio.sortedWith(
                compareByDescending<ClassicAsset> { it.bitRate() }
                    .thenByDescending { it.fileSize }
                    .thenBy { it.flavor },
            )
        }
        var lastError: Throwable? = null
        for (asset in ordered) {
            try {
                return materializeAsset(dispatch, asset, client.accountId, track, variant)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw FairPlayException(
            FairPlayErrorCode.INVALID_REQUEST,
            "Unable to decrypt a FairPlay Classic rendition for track ${track.id}: ${lastError?.message ?: "no usable asset"}",
            cause = lastError,
        )
    }

    private suspend fun materializeAsset(
        dispatch: dev.mochiplay.applemusic.amcore.ClassicDispatch,
        asset: ClassicAsset,
        accountId: String,
        track: Track,
        variant: AudioVariant?,
    ): AmFile {
        if (!asset.url.startsWith("https://", ignoreCase = true)) throw ClassicException("classic: media URL is not HTTPS")
        val keys = dispatch.deriveKeys(asset)
        val audioKey = keys["audio"] ?: throw ClassicException("classic asset is missing its audio track key")
        val dir = AmFile(rootDir, safeName(accountId.ifBlank { "account" })).apply { mkdirs() }
        val flavor = asset.flavor.ifBlank { "aac" }
        val dest = AmFile(dir, "${safeName(track.id)}-${safeName(variant?.id ?: "default")}-${asset.bitRate()}-${safeName(flavor)}.m4a")
        if (dest.isFile() && dest.length() > 0L) return dest

        val key = dest.absolutePath
        while (true) {
            if (dest.isFile() && dest.length() > 0L) return dest
            val mine = CompletableDeferred<AmFile>()
            val running = inflight.putIfAbsent(key, mine)
            if (running != null) {
                running.await()
                continue
            }
            try {
                downloadAndDecrypt(dispatch, asset, audioKey, dest)
                mine.complete(dest)
                return dest
            } catch (e: CancellationException) {
                mine.cancel(e)
                throw e
            } catch (e: Throwable) {
                mine.completeExceptionally(e)
                throw e
            } finally {
                inflight.remove(key, mine)
            }
        }
    }

    private suspend fun downloadAndDecrypt(
        dispatch: dev.mochiplay.applemusic.amcore.ClassicDispatch,
        asset: ClassicAsset,
        audioKey: TrackKey,
        dest: AmFile,
    ) {
        val parent = dest.absoluteFile.parentFile ?: throw ClassicException("classic: invalid cache path")
        if (!parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) throw ClassicException("classic: cannot create cache directory")
        val temp = AmFile(parent, ".${dest.name}.${amNanoTime()}.part")
        val request = AmRequest(
            method = "GET",
            url = asset.url,
            headers = dispatch.CDNHeaders(),
            options = RequestOptions(
                followRedirects = true,
                timeoutMs = 120_000L,
                connectTimeoutMs = 15_000L,
                sign = false,
                includeCookies = false,
                redactLogs = true,
            ),
        )
        val response: AmResponse = http.executeStream(request)
        try {
            if (response.statusCode !in 200..299) throw FairPlayException(
                FairPlayErrorCode.NETWORK_ERROR,
                "Classic media request failed (HTTP ${response.statusCode}).",
                serverStatus = response.statusCode,
            )
            val input: AmInputStream = if (response.readChunk != null) {
                ChunkInputStream(response)
            } else {
                AmByteArrayInputStream(response.body)
            }
            AmFileOutputStream(temp).use { out ->
                val stats = decryptMp4Stream(
                    input = input,
                    output = out,
                    keysByTrack = mapOf("audio" to TrackKey(audioKey.key.copyOf(), audioKey.iv.copyOf())),
                    opts = DecryptStreamOptions(),
                )
                out.sync()
                if ((stats.tracksDecrypted["audio"] ?: 0) <= 0) throw ClassicException("classic: decrypted stream contains no audio samples")
            }
            if (temp.length() <= 0L) throw ClassicException("classic: decrypted output is empty")
            if (dest.exists() && !dest.delete()) throw ClassicException("classic: cannot replace cached clear media")
            if (!temp.renameTo(dest)) {
                temp.copyTo(dest, overwrite = true)
            }
        } finally {
            temp.delete()
            response.close()
        }
    }

    private class ChunkInputStream(private val response: AmResponse) : AmInputStream() {
        private val buffer = ByteArray(16 * 1024)
        private var position = 0
        private var limit = 0
        private var ended = false

        private fun fill(): Boolean {
            if (position < limit) return true
            if (ended) return false
            val reader = response.readChunk ?: run { ended = true; return false }
            val count = reader(buffer, 0, buffer.size)
            if (count <= 0) {
                ended = true
                return false
            }
            position = 0
            limit = count
            return true
        }

        override fun read(): Int {
            if (!fill()) return -1
            return buffer[position++].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (!fill()) return -1
            val count = minOf(len, limit - position)
            buffer.copyInto(b, off, position, position + count)
            position += count
            return count
        }
    }

    private fun safeName(value: String): String = value.replace(Regex("[^A-Za-z0-9._-]"), "_").take(96)
}
