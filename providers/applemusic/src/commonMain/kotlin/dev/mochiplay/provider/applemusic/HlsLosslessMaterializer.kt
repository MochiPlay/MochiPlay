package dev.mochiplay.provider.applemusic

import dev.mochiplay.applemusic.internal.platform.AmFile
import dev.mochiplay.applemusic.internal.platform.amNanoTime
import dev.mochiplay.applemusic.internal.platform.ConcurrentMap
import dev.mochiplay.applemusic.internal.platform.AmByteArrayOutputStream
import dev.mochiplay.applemusic.internal.platform.AmFileOutputStream
import dev.mochiplay.applemusic.internal.platform.use
import io.ktor.http.Url

import dev.mochiplay.applemusic.amcore.AmCoreClient
import dev.mochiplay.applemusic.fairplay.ContentKeyDescriptor
import dev.mochiplay.applemusic.fairplay.PortedFairPlayEngine
import dev.mochiplay.applemusic.hls.FAIRPLAY_KEY_FORMAT
import dev.mochiplay.applemusic.hls.HlsByteRange
import dev.mochiplay.applemusic.hls.VideoVariant
import dev.mochiplay.applemusic.hls.parseAlacAudioGroup
import dev.mochiplay.applemusic.hls.parseMasterPlaylist
import dev.mochiplay.applemusic.internal.http.AmHttpClient
import dev.mochiplay.applemusic.internal.http.AmRequest
import dev.mochiplay.applemusic.internal.http.MediaHttp
import dev.mochiplay.applemusic.internal.http.RequestOptions
import dev.mochiplay.applemusic.schedule.retry
import dev.mochiplay.applemusic.mp4.CbcsDecrypter
import dev.mochiplay.applemusic.mp4.InitEncryption
import dev.mochiplay.applemusic.mp4.ProgressiveMuxOptions
import dev.mochiplay.applemusic.mp4.SampleEncryption
import dev.mochiplay.applemusic.mp4.muxProgressive
import dev.mochiplay.applemusic.mp4.plausibleAlac
import dev.mochiplay.applemusic.mp4.plausibilityChecker
import dev.mochiplay.provider.AudioFormat
import dev.mochiplay.provider.AudioVariant
import dev.mochiplay.provider.Quality
import dev.mochiplay.provider.Spatial
import dev.mochiplay.provider.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal fun catalogOffersOnlyLossyStereo(attributes: JsonObject): Boolean {
    val tiers = listOf("audioVariants", "audioTraits").flatMap { field ->
        (attributes[field] as? JsonArray).orEmpty().map { it.jsonPrimitive.content.lowercase() }
    }
    return "lossy-stereo" in tiers && "lossless" !in tiers && "hi-res-lossless" !in tiers
}

/**
 * Fetches, FairPlay-decrypts (`cbcs` / `/music/fps`), and remuxes Apple Music `enhancedHls`
 * ALAC Lossless (up to 24-bit/48kHz) and Hi-Res Lossless (up to 24-bit/192kHz) streams into
 * progressive, clear, faststart `.m4a` files for the host player.
 */
internal class HlsLosslessMaterializer(
    private val http: AmHttpClient,
    private val rootDir: AmFile,
    private val decodeAlacToWav: Boolean = !platformHasAlacDecoder(),
) {
    private val inflight = ConcurrentMap<String, CompletableDeferred<AmFile>>()
    private val json = Json { ignoreUnknownKeys = true }

    internal data class FpsSegment(
        val uri: String,
        val byteRange: HlsByteRange?,
        val keyUri: String,
        val durationSec: Double = 0.0,
    )

    internal data class FpsPlaylist(
        val initUri: String,
        val initRange: HlsByteRange?,
        val segments: List<FpsSegment>,
        val targetDurationSec: Int = 6,
    )

    internal data class EncSampleEntry(
        val index: Int, // 1-based
        val originalCodec: String,
        val encryption: InitEncryption,
        val clearEntry: ByteArray,
    )

    internal data class ParsedInit(
        val clearInit: ByteArray,
        val entries: Map<Int, EncSampleEntry>,
        val trackId: Int,
        val defaults: Map<Int, TrakDefaults>,
    )

    internal data class TrakDefaults(
        val defaultSampleDescriptionIndex: Int,
        val defaultSampleDuration: Int,
        val defaultSampleSize: Int,
        val defaultSampleFlags: Int,
    )

    internal data class RawKeyMaterial(val keyBytes: ByteArray, val ivBytes: ByteArray)

    internal data class PreparedHlsStream(
        val isDolby: Boolean,
        val isAlac: Boolean,
        val streamFormat: AudioFormat?,
        val mediaPlaylistUrl: String,
        val playlist: FpsPlaylist,
        val parsedInit: ParsedInit,
        val keysByUri: Map<String, RawKeyMaterial>,
    )

    /**
     * Resolves an enhanced HLS rendition (ALAC Lossless / Hi-Res / Dolby Atmos / Dolby Audio),
     * downloads only the tiny init segment and acquires its FairPlay key(s) without fetching any
     * audio segments. Used for instant, bounded-memory loopback streaming and head prefetching.
     */
    internal suspend fun prepareStream(
        client: AmCoreClient,
        track: Track,
        variant: AudioVariant?,
    ): PreparedHlsStream? {
        if (track.video || track.live) return null
        val quality = variant?.format?.quality
        val wantSpatial = variant?.format?.spatial
        val wantDolby = wantSpatial == Spatial.ATMOS || wantSpatial == Spatial.DOLBY_AUDIO
        if (wantDolby && (quality == Quality.HI_RES || quality == Quality.LOSSLESS)) return null
        val engine = client.fairPlay.engine as? PortedFairPlayEngine ?: return null
        if (!engine.isConfigured()) return null

        val masterUrl = resolveEnhancedHlsUrl(client, engine, track.id, checkSongTiers = variant.requiresLossless)
        if (masterUrl == null) {
            logStreamFailure("master-url")
            return null
        }
        val masterBody = fetchPlaylist(masterUrl, "master")
        val selectedUri: String
        val streamFormat: AudioFormat?
        if (wantDolby) {
            val wantAtmos = wantSpatial == Spatial.ATMOS
            val dolby = selectDolbyFromMaster(masterBody, masterUrl, wantAtmos) ?: return null
            selectedUri = dolby.uri
            streamFormat = null
        } else {
            val selected = selectStreamingAlac(masterBody, masterUrl, quality)
            if (selected == null) {
                logStreamFailure("alac-rendition")
                return null
            }
            selectedUri = selected.uri
            streamFormat = selected.streamFormat
        }

        val playlistText = fetchPlaylist(selectedUri, "playlist")
        val playlist = parseFpsPlaylist(playlistText, selectedUri)
        if (playlist.initUri.isBlank() || playlist.segments.isEmpty()) {
            logStreamFailure("playlist-structure")
            return null
        }

        // Fetch the tiny init segment and FairPlay certificate concurrently.
        val (initBytes, cert) = coroutineScope {
            val initDeferred = async { fetchBytes(playlist.initUri, playlist.initRange) }
            val certDeferred = async { runFpsStage("fps-cert") { engine.fetchCertificate(client.accountId) } }
            initDeferred.await() to certDeferred.await()
        }
        val parsedInit = parseAndClearInit(initBytes)
        if (parsedInit.entries.isEmpty()) return null

        val keysByUri = LinkedHashMap<String, RawKeyMaterial>()
        for (seg in playlist.segments) {
            val kUri = seg.keyUri
            if (kUri.isBlank() || kUri in keysByUri) continue
            val desc = ContentKeyDescriptor(keyUri = kUri, adamId = track.id, assetId = track.id)
            val challenge = runFpsStage("fps-spc") { engine.createSpcChallenge(desc, cert) }
            val ckc = runFpsStage("fps-license") {
                engine.acquireLicense(desc, challenge, client.accountId, client.storefront)
            }
            val material = runFpsStage("fps-unwrap") {
                engine.unwrapLicense(desc, ckc, client.accountId, challenge)
            }
            keysByUri[kUri] = RawKeyMaterial(material.key.keyBytes(), material.key.ivBytes())
        }

        return PreparedHlsStream(
            isDolby = wantDolby,
            isAlac = !wantDolby,
            streamFormat = streamFormat,
            mediaPlaylistUrl = selectedUri,
            playlist = playlist,
            parsedInit = parsedInit,
            keysByUri = keysByUri,
        )
    }

    /** Downloads and FairPlay-decrypts a single HLS segment on demand. */
    internal suspend fun fetchAndDecryptSegment(
        prepared: PreparedHlsStream,
        index: Int,
    ): ByteArray {
        val seg = prepared.playlist.segments[index]
        val raw = fetchBytes(seg.uri, seg.byteRange)
        val keyMat = prepared.keysByUri[seg.keyUri]
            ?: error("hls-alac: missing FairPlay key for ${seg.keyUri}")
        return decryptAndClearFragment(raw, prepared.parsedInit, keyMat)
    }

    suspend fun materialize(client: AmCoreClient, track: Track, variant: AudioVariant?): AmFile? {
        if (track.video || track.live) return null
        val quality = variant?.format?.quality
        val wantSpatial = variant?.format?.spatial
        val wantDolby = wantSpatial == Spatial.ATMOS || wantSpatial == Spatial.DOLBY_AUDIO
        // Respect explicit low-bitrate selections; Dolby spatial, default/unspecified, lossless, and hi-res all use enhanced HLS.
        if (!wantDolby && (quality == Quality.EFFICIENT || quality == Quality.HIGH && variant.id != "default")) {
            return null
        }
        val engine = client.fairPlay.engine as? PortedFairPlayEngine ?: return null
        if (!engine.isConfigured()) return null

        val masterUrl = resolveEnhancedHlsUrl(client, engine, track.id) ?: return null
        val masterBody = fetchBytes(masterUrl, null).decodeToString()
        val selectedUri: String
        val dest: AmFile
        val dir = AmFile(rootDir, safeName(client.accountId.ifBlank { "account" })).apply { mkdirs() }
        if (wantDolby) {
            val wantAtmos = wantSpatial == Spatial.ATMOS
            val dolby = selectDolbyFromMaster(masterBody, masterUrl, wantAtmos) ?: return null
            selectedUri = dolby.uri
            dest = AmFile(dir, "${safeName(track.id)}-${if (wantAtmos) "atmos" else "dolby"}-${dolby.bandwidth}.m4a")
        } else {
            val selected: AlacCandidate = selectAlacFromMaster(masterBody, masterUrl, quality) ?: return null
            val rate = selected.sampleRate.takeIf { it > 0 } ?: 44100
            val depth = selected.bitDepth.takeIf { it > 0 } ?: 16
            val ext = if (decodeAlacToWav) "wav" else "m4a"
            selectedUri = selected.uri
            dest = AmFile(dir, "${safeName(track.id)}-alac-$rate-$depth.$ext")
        }
        if (dest.isFile() && dest.length() > 0L) return dest

        val lockKey = dest.absolutePath
        while (true) {
            if (dest.isFile() && dest.length() > 0L) return dest
            val mine = CompletableDeferred<AmFile>()
            val existing = inflight.putIfAbsent(lockKey, mine)
            if (existing != null) {
                existing.await()
                continue
            }
            try {
                buildClearAlacAmFile(client, engine, track, selectedUri, dest, isDolby = wantDolby)
                mine.complete(dest)
                return dest
            } catch (e: CancellationException) {
                mine.cancel(e)
                throw e
            } catch (e: Throwable) {
                mine.completeExceptionally(e)
                throw e
            } finally {
                inflight.remove(lockKey, mine)
            }
        }
    }

    internal data class DolbyCandidate(
        val uri: String,
        val bandwidth: Int,
        val isAtmos: Boolean,
    )

    internal fun selectDolbyFromMaster(body: String, baseUrl: String, wantAtmos: Boolean): DolbyCandidate? {
        val candidates = mutableListOf<DolbyCandidate>()
        var pendingAttrs: Map<String, String>? = null
        for (rawLine in body.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            when {
                line.startsWith("#EXT-X-STREAM-INF:") -> {
                    pendingAttrs = parseAttrs(line.removePrefix("#EXT-X-STREAM-INF:"))
                }
                !line.startsWith("#") && pendingAttrs != null -> {
                    val attrs = pendingAttrs
                    pendingAttrs = null
                    val codecs = attrs["CODECS"].orEmpty().lowercase()
                    val audioGroup = attrs["AUDIO"].orEmpty().lowercase()
                    val isAtmos = codecs.contains("ec-3") || codecs.contains("ec+3") ||
                        audioGroup.contains("atmos") || audioGroup.contains("ec3")
                    val isAc3 = codecs.contains("ac-3") || audioGroup.contains("ac3")
                    if ((wantAtmos && isAtmos) || (!wantAtmos && (isAc3 || isAtmos))) {
                        val bw = attrs["BANDWIDTH"]?.toIntOrNull() ?: attrs["AVERAGE-BANDWIDTH"]?.toIntOrNull() ?: 0
                        candidates.add(DolbyCandidate(resolveUrl(baseUrl, line), bw, isAtmos))
                    }
                }
            }
        }
        return if (wantAtmos) {
            candidates.maxByOrNull { it.bandwidth }
        } else {
            candidates.sortedWith(compareBy<DolbyCandidate> { it.isAtmos }.thenByDescending { it.bandwidth }).firstOrNull()
        }
    }

    internal data class AlacCandidate(
        val uri: String,
        val sampleRate: Int,
        val bitDepth: Int,
        val bandwidth: Int,
    ) {
        // BANDWIDTH is the HLS peak transport budget, not the ALAC audio bitrate.
        val streamFormat get() = AudioFormat(
            quality = if (sampleRate > 48_000) Quality.HI_RES else Quality.LOSSLESS,
            codec = "ALAC",
            sampleRate = sampleRate.takeIf { it > 0 },
            bitDepth = bitDepth.takeIf { it > 0 },
            spatial = Spatial.STEREO,
        )
    }

    /** Hi-Res prefers the highest available ALAC. Ordinary lossless still caps the rate at 48 kHz. */
    internal fun selectStreamingAlac(body: String, baseUrl: String, quality: Quality?): AlacCandidate? =
        selectAlacFromMaster(body, baseUrl, quality, streaming = true)

    internal fun selectAlacFromMaster(
        body: String,
        baseUrl: String,
        quality: Quality?,
        streaming: Boolean = false,
    ): AlacCandidate? {
        val mediaByGroup = linkedMapOf<String, Pair<Int, Int>>()
        val candidates = mutableListOf<AlacCandidate>()
        var hasAac = false
        var pendingAttrs: Map<String, String>? = null
        val alacGroupRe = Regex("""audio-alac-(?:(?:stereo|mono)-)?(\d+)-(\d+)""", RegexOption.IGNORE_CASE)

        for (rawLine in body.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            when {
                line.startsWith("#EXT-X-MEDIA:") -> {
                    val attrs = parseAttrs(line.removePrefix("#EXT-X-MEDIA:"))
                    if (attrs["TYPE"].equals("AUDIO", true)) {
                        val groupId = attrs["GROUP-ID"].orEmpty()
                        val sr = attrs["SAMPLE-RATE"]?.toIntOrNull() ?: 0
                        val bd = attrs["BIT-DEPTH"]?.toIntOrNull() ?: 0
                        if (groupId.isNotBlank() && (sr > 0 || bd > 0)) {
                            mediaByGroup[groupId] = sr to bd
                        }
                    }
                }
                line.startsWith("#EXT-X-STREAM-INF:") -> {
                    pendingAttrs = parseAttrs(line.removePrefix("#EXT-X-STREAM-INF:"))
                }
                !line.startsWith("#") && pendingAttrs != null -> {
                    val attrs = pendingAttrs
                    pendingAttrs = null
                    val codecs = attrs["CODECS"].orEmpty().lowercase()
                    val audioGroup = attrs["AUDIO"].orEmpty()
                    val alacGroup = audioGroup.startsWith("audio-alac", true)
                    if (streaming && codecs.split(',').any { it.trim().startsWith("mp4a.40.") }) hasAac = true
                    if (codecs.contains("alac") || (alacGroup && (!streaming || codecs.isEmpty()))) {
                        val fromMedia = mediaByGroup[audioGroup]
                        val group = parseAlacAudioGroup(audioGroup)
                        val match = alacGroupRe.find(audioGroup)
                        val sr = attrs["SAMPLE-RATE"]?.toIntOrNull()?.takeIf { streaming && it > 0 }
                            ?: fromMedia?.first?.takeIf { it > 0 }
                            ?: group?.sampleRate
                            ?: match?.groupValues?.get(1)?.toIntOrNull() ?: if (streaming) 0 else 44_100
                        val bd = attrs["BIT-DEPTH"]?.toIntOrNull()?.takeIf { streaming && it > 0 }
                            ?: fromMedia?.second?.takeIf { it > 0 }
                            ?: group?.bitDepth
                            ?: match?.groupValues?.get(2)?.toIntOrNull() ?: if (streaming) 0 else 16
                        val bw = attrs["BANDWIDTH"]?.toIntOrNull() ?: attrs["AVERAGE-BANDWIDTH"]?.toIntOrNull() ?: 0
                        candidates.add(AlacCandidate(resolveUrl(baseUrl, line), sr, bd, bw))
                    }
                }
            }
        }
        val filtered = when (quality) {
            Quality.LOSSLESS -> candidates.filter { it.sampleRate <= 48_000 }
            Quality.HI_RES, Quality.OTHER, Quality.HIGH, null -> candidates
            Quality.EFFICIENT -> emptyList()
        }
        if (streaming && filtered.isEmpty() && hasAac && (quality == Quality.HI_RES || quality == Quality.LOSSLESS)) {
            throw AacOnlyRendition()
        }
        val available = if (!streaming && quality != Quality.EFFICIENT) filtered.ifEmpty { candidates } else filtered
        return available.maxWithOrNull(compareBy({ it.sampleRate }, { it.bitDepth }, { it.bandwidth }))
    }

    private suspend fun resolveEnhancedHlsUrl(
        client: AmCoreClient,
        engine: PortedFairPlayEngine,
        adamId: String,
        checkSongTiers: Boolean = false,
    ): String? {
        val sf = client.storefront.lowercase().ifBlank { "us" }
        val fromAmp = runCatching {
            val raw = client.amp.doJson(
                "/v1/catalog/$sf/songs/$adamId",
                mapOf("extend" to if (checkSongTiers) "extendedAssetUrls,audioVariants" else "extendedAssetUrls"),
                allowAnonymousFallback = false,
            )
            val data = raw["data"]?.jsonArray?.firstOrNull()?.jsonObject ?: return@runCatching null
            val attrs = data["attributes"]?.jsonObject ?: return@runCatching null
            val ext = attrs["extendedAssetUrls"] as? JsonObject
            val url = ext?.get("enhancedHls")?.jsonPrimitive?.content?.takeIf { it.startsWith("https://", true) }
            if (url == null && checkSongTiers && catalogOffersOnlyLossyStereo(attrs)) throw AacOnlyRendition()
            url
        }.onFailure {
            if (it is CancellationException || it is AacOnlyRendition) throw it
            if (checkSongTiers) logStreamFailure("catalog", it)
        }.getOrNull()
        if (!fromAmp.isNullOrBlank()) return fromAmp

        return runCatching {
            val dispatched = engine.dispatch(
                dev.mochiplay.applemusic.fairplay.FairPlayDispatchRequest(
                    adamId = adamId,
                    accountId = client.accountId,
                    storefront = client.storefront,
                ),
            )
            dispatched.playlistUrl.takeIf { it.startsWith("https://", true) }
        }.onFailure { if (it is CancellationException) throw it }.getOrNull()
    }

    private suspend fun buildClearAlacAmFile(
        client: AmCoreClient,
        engine: PortedFairPlayEngine,
        track: Track,
        mediaPlaylistUrl: String,
        dest: AmFile,
        isDolby: Boolean = false,
    ) {
        val playlistText = fetchBytes(mediaPlaylistUrl, null).decodeToString()
        val playlist = parseFpsPlaylist(playlistText, mediaPlaylistUrl)
        require(playlist.initUri.isNotBlank() && playlist.segments.isNotEmpty()) {
            "hls-alac: media playlist missing init segment or segments"
        }

        val initBytes = fetchBytes(playlist.initUri, playlist.initRange)
        val parsedInit = parseAndClearInit(initBytes)
        require(parsedInit.entries.isNotEmpty()) {
            "hls-alac: init segment contains no protected audio sample entries"
        }

        // Acquire one FairPlay license per distinct skd:// key URI referenced by the track.
        val cert = runFpsStage("fps-cert") { engine.fetchCertificate(client.accountId) }
        val keysByUri = LinkedHashMap<String, RawKeyMaterial>()
        for (seg in playlist.segments) {
            val kUri = seg.keyUri
            if (kUri.isBlank() || kUri in keysByUri) continue
            val desc = ContentKeyDescriptor(keyUri = kUri, adamId = track.id, assetId = track.id)
            val challenge = runFpsStage("fps-spc") { engine.createSpcChallenge(desc, cert) }
            val ckc = runFpsStage("fps-license") {
                engine.acquireLicense(desc, challenge, client.accountId, client.storefront)
            }
            val material = runFpsStage("fps-unwrap") {
                engine.unwrapLicense(desc, ckc, client.accountId, challenge)
            }
            keysByUri[kUri] = RawKeyMaterial(material.key.keyBytes(), material.key.ivBytes())
        }

        val parent = dest.absoluteFile.parentFile ?: error("hls-alac: invalid cache path")
        if (!parent.isDirectory() && !parent.mkdirs()) error("hls-alac: cannot create cache dir")
        val temp = AmFile(parent, ".${dest.name}.${amNanoTime()}.part")
        try {
            if (!isDolby && decodeAlacToWav) {
                // Stream download -> decrypt -> decode one segment at a time directly to disk
                // so offline downloads never hold the entire track in memory.
                val dec = dev.mochiplay.applemusic.mp4.AlacFragmentWavDecoder(parsedInit.clearInit)
                val placeholder = dec.header(0L)
                AmFileOutputStream(temp).use { out ->
                    out.write(placeholder, 0, placeholder.size)
                    for (seg in playlist.segments) {
                        val raw = fetchBytes(seg.uri, seg.byteRange)
                        val keyMat = keysByUri[seg.keyUri]
                            ?: error("hls-alac: missing FairPlay key for ${seg.keyUri}")
                        val clearFrag = decryptAndClearFragment(raw, parsedInit, keyMat)
                        dec.decodeFragment(clearFrag) { pcm, len -> out.write(pcm, 0, len) }
                    }
                    out.flush()
                    out.sync()
                }
                require(dec.totalSamples > 0L && dec.totalBytes > 0L) {
                    "hls-alac: decoded WAV output is invalid (samples=${dec.totalSamples}, bytes=${dec.totalBytes})"
                }
                require(dec.totalBytes <= 0xFFFF_FFFFL - placeholder.size) {
                    "hls-alac: output exceeds 4 GiB RIFF limit"
                }
                dev.mochiplay.applemusic.internal.platform.AmRandomAccessFile(temp, "rw").use { raf ->
                    raf.seek(0L)
                    raf.write(dec.header(dec.totalBytes))
                    raf.flush()
                }
            } else {
                // Download and decrypt fragments in parallel with bounded concurrency.
                val gate = Semaphore(4)
                val clearFragments = coroutineScope {
                    playlist.segments.map { seg ->
                        async {
                            gate.withPermit {
                                val raw = fetchBytes(seg.uri, seg.byteRange)
                                val keyMat = keysByUri[seg.keyUri]
                                    ?: error("hls-alac: missing FairPlay key for ${seg.keyUri}")
                                decryptAndClearFragment(raw, parsedInit, keyMat)
                            }
                        }
                    }.awaitAll()
                }
                val muxed = muxProgressive(
                    init = parsedInit.clearInit,
                    fragments = clearFragments,
                    opts = ProgressiveMuxOptions(verifyInline = false),
                )
                val codecOk = if (isDolby) {
                    muxed.codec == "ec-3" || muxed.codec == "ac-3"
                } else {
                    muxed.codec == "alac"
                }
                require(codecOk && muxed.sampleCount > 0 && muxed.bytes.isNotEmpty()) {
                    "hls-${if (isDolby) "dolby" else "alac"}: muxed output is invalid (codec=${muxed.codec}, samples=${muxed.sampleCount})"
                }
                AmFileOutputStream(temp).use { out ->
                    out.write(muxed.bytes)
                    out.sync()
                }
            }
            if (temp.length() <= 0L) error("hls-alac: output file is empty")
            if (dest.exists() && !dest.delete()) error("hls-alac: cannot replace cached ALAC file")
            if (!temp.renameTo(dest)) {
                temp.copyTo(dest, overwrite = true)
            }
        } finally {
            temp.delete()
        }
    }

    internal fun parseFpsPlaylist(text: String, baseUrl: String): FpsPlaylist {
        var initUri = ""
        var initRange: HlsByteRange? = null
        var activeFairPlayKey = ""
        var pendingRange: HlsByteRange? = null
        var pendingDuration = 0.0
        var targetDuration = 0
        var lastEnd = 0L
        val segments = mutableListOf<FpsSegment>()

        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            when {
                line.startsWith("#EXT-X-TARGETDURATION:") -> {
                    targetDuration = line.removePrefix("#EXT-X-TARGETDURATION:").trim().toIntOrNull() ?: targetDuration
                }
                line.startsWith("#EXT-X-MAP:") -> {
                    val attrs = parseAttrs(line.removePrefix("#EXT-X-MAP:"))
                    initUri = resolveUrl(baseUrl, attrs["URI"].orEmpty())
                    initRange = parseRange(attrs["BYTERANGE"], 0L)
                }
                line.startsWith("#EXT-X-KEY:") -> {
                    val attrs = parseAttrs(line.removePrefix("#EXT-X-KEY:"))
                    val fmt = attrs["KEYFORMAT"].orEmpty().lowercase()
                    val method = attrs["METHOD"].orEmpty().uppercase()
                    if (fmt.contains("streamingkeydelivery") || fmt == FAIRPLAY_KEY_FORMAT) {
                        activeFairPlayKey = if (method == "NONE") "" else attrs["URI"].orEmpty()
                    }
                }
                line.startsWith("#EXTINF:") -> {
                    val durText = line.removePrefix("#EXTINF:").substringBefore(',').trim()
                    pendingDuration = durText.toDoubleOrNull()?.takeIf { it > 0.0 } ?: 0.0
                }
                line.startsWith("#EXT-X-BYTERANGE:") -> {
                    pendingRange = parseRange(line.removePrefix("#EXT-X-BYTERANGE:"), lastEnd)
                }
                !line.startsWith("#") -> {
                    val br = pendingRange
                    if (br != null) lastEnd = br.offset + br.length
                    segments.add(FpsSegment(resolveUrl(baseUrl, line), br, activeFairPlayKey, pendingDuration))
                    pendingRange = null
                    pendingDuration = 0.0
                }
            }
        }
        val maxSegDur = segments.maxOfOrNull { it.durationSec } ?: 0.0
        val effectiveTarget = maxOf(targetDuration, kotlin.math.ceil(maxSegDur).toInt(), 1)
        return FpsPlaylist(initUri, initRange, segments, effectiveTarget)
    }

    private fun parseAttrs(raw: String): Map<String, String> {
        val out = linkedMapOf<String, String>()
        var i = 0
        while (i < raw.length) {
            while (i < raw.length && (raw[i] == ',' || raw[i] == ' ')) i++
            val eq = raw.indexOf('=', i)
            if (eq < 0) break
            val key = raw.substring(i, eq).trim().uppercase()
            i = eq + 1
            val value = if (i < raw.length && raw[i] == '"') {
                val end = raw.indexOf('"', i + 1)
                if (end < 0) raw.substring(i + 1).also { i = raw.length }
                else raw.substring(i + 1, end).also { i = end + 1 }
            } else {
                val comma = raw.indexOf(',', i)
                if (comma < 0) raw.substring(i).trim().also { i = raw.length }
                else raw.substring(i, comma).trim().also { i = comma + 1 }
            }
            out[key] = value
        }
        return out
    }

    private fun parseRange(raw: String?, previousEnd: Long): HlsByteRange? {
        if (raw.isNullOrBlank()) return null
        val parts = raw.trim().split('@')
        val len = parts[0].toLongOrNull() ?: return null
        val off = parts.getOrNull(1)?.toLongOrNull() ?: previousEnd
        return HlsByteRange(len, off)
    }

    private fun resolveUrl(baseUrl: String, ref: String): String {
        val clean = ref.trim()
        if (clean.startsWith("http://", true) || clean.startsWith("https://", true)) return clean
        return dev.mochiplay.applemusic.internal.http.resolveAmHttpUrl(baseUrl, clean)
    }

    private inline fun <T> runFpsStage(stage: String, block: () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logStreamFailure(stage, e)
        throw e
    }

    internal suspend fun fetchPlaylist(url: String, stage: String): String = try {
        // Retry just the idempotent GET, never the whole preparation or a failed quality selection.
        retry(maxRetries = 1) { fetchBytes(url, null) }.decodeToString()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logStreamFailure(stage, e)
        throw e
    }

    private suspend fun fetchBytes(url: String, range: HlsByteRange?): ByteArray {
        val headers = if (range != null && range.length > 0L) {
            mapOf("Range" to "bytes=${range.offset}-${range.offset + range.length - 1}")
        } else {
            emptyMap()
        }
        val req = AmRequest(
            method = "GET",
            url = url,
            headers = headers,
            options = RequestOptions(
                followRedirects = true,
                timeoutMs = 60_000L,
                connectTimeoutMs = 15_000L,
                sign = false,
                includeCookies = false,
                redactLogs = true,
            ),
        )
        val resp = http.execute(req)
        try {
            if (!resp.isSuccessful) throw MediaHttp.failure(resp)
            return resp.readCancellable()
        } finally {
            resp.close()
        }
    }

    // ---- Minimal ISO BMFF init/fragment parser & cbcs decrypter ----------------------------

    private data class Box(val type: String, val start: Int, val payloadStart: Int, val end: Int) {
        val payloadSize: Int get() = end - payloadStart
    }

    private fun ByteArray.u8(at: Int) = this[at].toInt() and 0xFF
    private fun ByteArray.i32(at: Int): Int =
        ((this[at].toInt() and 0xFF) shl 24) or
            ((this[at + 1].toInt() and 0xFF) shl 16) or
            ((this[at + 2].toInt() and 0xFF) shl 8) or
            (this[at + 3].toInt() and 0xFF)
    private fun ByteArray.u32(at: Int): Long = i32(at).toLong() and 0xFFFFFFFFL
    private fun ByteArray.i64(at: Int): Long = (i32(at).toLong() shl 32) or u32(at + 4)
    private fun ByteArray.fourCC(at: Int): String = CharArray(4) { (this[at + it].toInt() and 0xFF).toChar() }.concatToString()
    private fun ByteArray.put32(at: Int, v: Int) {
        this[at] = (v ushr 24).toByte()
        this[at + 1] = (v ushr 16).toByte()
        this[at + 2] = (v ushr 8).toByte()
        this[at + 3] = v.toByte()
    }

    private fun scan(buf: ByteArray, start: Int = 0, end: Int = buf.size): List<Box> {
        val out = mutableListOf<Box>()
        var p = start
        while (p + 8 <= end) {
            var sz = buf.i32(p)
            val typ = buf.fourCC(p + 4)
            var hdr = 8
            if (sz == 1) {
                require(p + 16 <= end)
                sz = buf.i64(p + 8).toInt()
                hdr = 16
            } else if (sz == 0) {
                sz = end - p
            }
            if (sz < hdr || p + sz > end) break
            out.add(Box(typ, p, p + hdr, p + sz))
            p += sz
        }
        return out
    }

    private fun makeBox(type: String, payload: ByteArray): ByteArray {
        val out = ByteArray(8 + payload.size)
        out.put32(0, out.size)
        for (i in 0..3) out[4 + i] = type[i].code.toByte()
        payload.copyInto(out, 8)
        return out
    }

    private fun concat(parts: List<ByteArray>): ByteArray {
        val out = AmByteArrayOutputStream()
        for (p in parts) out.write(p)
        return out.toByteArray()
    }

    private fun parseAndClearInit(init: ByteArray): ParsedInit {
        val entries = linkedMapOf<Int, EncSampleEntry>()
        val defaults = linkedMapOf<Int, TrakDefaults>()
        var trackId = 1

        fun rebuildBox(box: Box): ByteArray {
            if (box.type == "pssh" || box.type == "sinf") return ByteArray(0)
            if (box.type == "stsd") {
                val versionFlags = init.copyOfRange(box.payloadStart, box.payloadStart + 4)
                val children = scan(init, box.payloadStart + 8, box.end)
                val clearEntries = mutableListOf<ByteArray>()
                var idx = 0
                for (child in children) {
                    idx++
                    if (child.type == "enca") {
                        val parsed = parseEncAudioEntry(init, child, idx)
                        entries[idx] = parsed
                        clearEntries.add(parsed.clearEntry)
                    } else {
                        clearEntries.add(init.copyOfRange(child.start, child.end))
                    }
                }
                // Collapse to a single clear sample entry so remuxed progressive M4A has one `alac` entry.
                val single = listOfNotNull(clearEntries.firstOrNull())
                val countBytes = ByteArray(4).also { it.put32(0, single.size) }
                return makeBox("stsd", concat(listOf(versionFlags, countBytes) + single))
            }
            if (box.type == "tkhd") {
                val ver = init.u8(box.payloadStart)
                trackId = init.i32(box.payloadStart + if (ver == 1) 20 else 12)
                return init.copyOfRange(box.start, box.end)
            }
            if (box.type == "trex") {
                val tid = init.i32(box.payloadStart + 4)
                defaults[tid] = TrakDefaults(
                    defaultSampleDescriptionIndex = init.i32(box.payloadStart + 8),
                    defaultSampleDuration = init.i32(box.payloadStart + 12),
                    defaultSampleSize = init.i32(box.payloadStart + 16),
                    defaultSampleFlags = init.i32(box.payloadStart + 20),
                )
                return init.copyOfRange(box.start, box.end)
            }
            if (box.type in setOf("moov", "trak", "mdia", "minf", "stbl", "mvex", "edts", "dinf")) {
                val rebuilt = scan(init, box.payloadStart, box.end).map(::rebuildBox).filter { it.isNotEmpty() }
                return makeBox(box.type, concat(rebuilt))
            }
            return init.copyOfRange(box.start, box.end)
        }

        val roots = scan(init).map(::rebuildBox).filter { it.isNotEmpty() }
        return ParsedInit(concat(roots), entries, trackId, defaults)
    }

    private fun parseEncAudioEntry(buf: ByteArray, entry: Box, index: Int): EncSampleEntry {
        // AudioSampleEntry v0 fixed header is 28 bytes inside payload.
        val fixedHeader = buf.copyOfRange(entry.payloadStart, entry.payloadStart + 28)
        val children = scan(buf, entry.payloadStart + 28, entry.end)
        var originalCodec = "alac"
        var scheme = "cbcs"
        var cryptBlocks = 0
        var skipBlocks = 0
        var perSampleIvSize = 0
        var constantIv = ByteArray(0)
        var keyId = ByteArray(0)
        val clearChildren = mutableListOf<ByteArray>()

        for (child in children) {
            if (child.type == "sinf") {
                for (sub in scan(buf, child.payloadStart, child.end)) {
                    when (sub.type) {
                        "frma" -> originalCodec = buf.fourCC(sub.payloadStart)
                        "schm" -> if (sub.payloadSize >= 8) scheme = buf.fourCC(sub.payloadStart + 4)
                        "schi" -> for (leaf in scan(buf, sub.payloadStart, sub.end)) {
                            if (leaf.type == "tenc") {
                                val ver = buf.u8(leaf.payloadStart)
                                if (ver >= 1 && leaf.payloadSize >= 6) {
                                    val pattern = buf.u8(leaf.payloadStart + 5)
                                    cryptBlocks = (pattern ushr 4) and 0x0F
                                    skipBlocks = pattern and 0x0F
                                }
                                perSampleIvSize = buf.u8(leaf.payloadStart + 7)
                                keyId = buf.copyOfRange(leaf.payloadStart + 8, leaf.payloadStart + 24)
                                if (perSampleIvSize == 0 && leaf.payloadSize >= 25) {
                                    val ivLen = buf.u8(leaf.payloadStart + 24)
                                    if (leaf.payloadSize >= 25 + ivLen) {
                                        constantIv = buf.copyOfRange(leaf.payloadStart + 25, leaf.payloadStart + 25 + ivLen)
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                clearChildren.add(buf.copyOfRange(child.start, child.end))
            }
        }
        val enc = InitEncryption(
            scheme = scheme,
            defaultPerSampleIvSize = perSampleIvSize,
            defaultConstantIv = constantIv,
            defaultCryptByteBlock = cryptBlocks,
            defaultSkipByteBlock = skipBlocks,
            keyId = keyId,
        )
        val clearEntry = makeBox(originalCodec, concat(listOf(fixedHeader) + clearChildren))
        return EncSampleEntry(index, originalCodec, enc, clearEntry)
    }

    private fun decryptAndClearFragment(src: ByteArray, init: ParsedInit, keyMat: RawKeyMaterial): ByteArray {
        val frag = src.copyOf()
        val roots = scan(frag)
        val outParts = mutableListOf<ByteArray>()
        for (root in roots) {
            if (root.type != "moof") {
                if (root.type != "pssh") outParts.add(frag.copyOfRange(root.start, root.end))
                continue
            }
            var implicitBase = root.start.toLong()
            val moofChildren = mutableListOf<ByteArray>()
            var removedBytes = 0
            val trafBoxes = scan(frag, root.payloadStart, root.end)
            for (box in trafBoxes) {
                if (box.type != "traf") {
                    if (box.type in setOf("senc", "saiz", "saio", "pssh")) {
                        removedBytes += box.end - box.start
                    } else {
                        moofChildren.add(frag.copyOfRange(box.start, box.end))
                    }
                    continue
                }
                val tfhd = scan(frag, box.payloadStart, box.end).firstOrNull { it.type == "tfhd" }
                if (tfhd == null) {
                    moofChildren.add(frag.copyOfRange(box.start, box.end))
                    continue
                }
                val flags = frag.i32(tfhd.payloadStart) and 0xFFFFFF
                val tid = frag.i32(tfhd.payloadStart + 4)
                val trex = init.defaults[tid]
                var pos = tfhd.payloadStart + 8
                val base = when {
                    flags and 0x01 != 0 -> frag.i64(pos).also { pos += 8 }
                    flags and 0x020000 != 0 -> root.start.toLong()
                    else -> implicitBase
                }
                val descIndexPos = if (flags and 0x02 != 0) pos else -1
                val descIndex = if (flags and 0x02 != 0) frag.i32(pos).also { pos += 4 }
                    else trex?.defaultSampleDescriptionIndex ?: 1
                val defaultDur = if (flags and 0x08 != 0) frag.i32(pos).also { pos += 4 }
                    else trex?.defaultSampleDuration ?: 0
                val defaultSize = if (flags and 0x10 != 0) frag.i32(pos).also { pos += 4 }
                    else trex?.defaultSampleSize ?: 0
                if (flags and 0x20 != 0) pos += 4 // defaultSampleFlags

                // Patch tfhd sampleDescriptionIndex to 1 to match the single collapsed clear `alac` entry.
                if (descIndexPos >= 0 && descIndex != 1) {
                    frag.put32(descIndexPos, 1)
                }

                if (tid == init.trackId) {
                    val entry = init.entries[descIndex] ?: init.entries.values.first()
                    val iv = chooseIv(frag, box, base, defaultSize, entry.encryption, keyMat, entry.originalCodec)
                    val decrypter = CbcsDecrypter(
                        key = keyMat.keyBytes,
                        defaultIv = iv,
                        cryptBlocks = entry.encryption.defaultCryptByteBlock,
                        skipBlocks = entry.encryption.defaultSkipByteBlock,
                    )
                    var offset = base
                    for (trun in scan(frag, box.payloadStart, box.end).filter { it.type == "trun" }) {
                        val trunFlags = frag.i32(trun.payloadStart) and 0xFFFFFF
                        val count = frag.i32(trun.payloadStart + 4)
                        var cur = trun.payloadStart + 8
                        if (trunFlags and 0x01 != 0) {
                            offset = base + frag.i32(cur).toLong()
                            cur += 4
                        }
                        if (trunFlags and 0x04 != 0) cur += 4 // firstSampleFlags
                        repeat(count) {
                            if (trunFlags and 0x100 != 0) cur += 4 else defaultDur
                            val sampleSize = if (trunFlags and 0x200 != 0) frag.i32(cur).also { cur += 4 } else defaultSize
                            if (trunFlags and 0x400 != 0) cur += 4
                            if (trunFlags and 0x800 != 0) cur += 4
                            val start = offset.toInt()
                            if (sampleSize > 0 && start >= 0 && start + sampleSize <= frag.size) {
                                val sample = frag.copyOfRange(start, start + sampleSize)
                                decrypter.decryptSample(sample, SampleEncryption())
                                sample.copyInto(frag, start)
                            }
                            offset += sampleSize
                        }
                    }
                    implicitBase = offset
                }

                // Strip senc/saiz/saio/pssh from traf and track total bytes removed to adjust trun data_offset.
                var trafRemoved = 0
                val keptKids = mutableListOf<Box>()
                for (kid in scan(frag, box.payloadStart, box.end)) {
                    if (kid.type in setOf("senc", "saiz", "saio", "pssh")) {
                        trafRemoved += kid.end - kid.start
                    } else {
                        keptKids.add(kid)
                    }
                }
                removedBytes += trafRemoved
                val trafParts = keptKids.map { kid ->
                    val raw = frag.copyOfRange(kid.start, kid.end)
                    if (kid.type == "trun" && removedBytes > 0) {
                        val trunFlags = raw.i32(8) and 0xFFFFFF
                        if (trunFlags and 0x01 != 0) {
                            val origOffset = raw.i32(16)
                            raw.put32(16, origOffset - removedBytes)
                        }
                    }
                    raw
                }
                moofChildren.add(makeBox("traf", concat(trafParts)))
            }
            outParts.add(makeBox("moof", concat(moofChildren)))
        }
        return concat(outParts)
    }

    private fun chooseIv(
        frag: ByteArray,
        traf: Box,
        base: Long,
        defaultSize: Int,
        enc: InitEncryption,
        keyMat: RawKeyMaterial,
        codec: String = "alac",
    ): ByteArray {
        val candidates = listOf(enc.defaultConstantIv, keyMat.ivBytes).filter { it.size == 8 || it.size == 16 }
        if (candidates.size <= 1) return candidates.firstOrNull() ?: keyMat.ivBytes
        // Peek first sample to pick the IV that produces a plausible frame header for this codec.
        val trun = scan(frag, traf.payloadStart, traf.end).firstOrNull { it.type == "trun" } ?: return candidates.first()
        val trunFlags = frag.i32(trun.payloadStart) and 0xFFFFFF
        var cur = trun.payloadStart + 8
        var offset = base
        if (trunFlags and 0x01 != 0) {
            offset = base + frag.i32(cur).toLong()
            cur += 4
        }
        if (trunFlags and 0x04 != 0) cur += 4
        if (trunFlags and 0x100 != 0) cur += 4
        val sampleSize = if (trunFlags and 0x200 != 0) frag.i32(cur) else defaultSize
        val start = offset.toInt()
        if (sampleSize <= 0 || start < 0 || start + sampleSize > frag.size) return candidates.first()
        val sample = frag.copyOfRange(start, start + sampleSize)
        val checker = plausibilityChecker(codec)
        for (iv in candidates) {
            val test = sample.copyOf()
            CbcsDecrypter(keyMat.keyBytes, iv, enc.defaultCryptByteBlock, enc.defaultSkipByteBlock)
                .decryptSample(test, SampleEncryption())
            val ok = if (checker != null) checker(listOf(test)) else plausibleAlac(test)
            if (ok) return iv
        }
        return candidates.first()
    }

    private fun safeName(value: String): String = value.replace(Regex("[^A-Za-z0-9._-]"), "_").take(96)
}
