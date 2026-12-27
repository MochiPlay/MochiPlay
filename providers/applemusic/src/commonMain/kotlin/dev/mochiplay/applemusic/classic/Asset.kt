package dev.mochiplay.applemusic.classic

import dev.mochiplay.applemusic.internal.crypto.AmEncoding
import dev.mochiplay.applemusic.internal.platform.AmInputStream
import dev.mochiplay.applemusic.internal.crypto.AmCrypto

/** Reports that no Classic audio (.m4p) assets were present. */
class NoAudioAssetsException : ClassicException("classic: dispatch response contains no Classic audio assets")

/** Reports that Classic audio assets exist, but all exceed the requested max bitrate. */
class BitRateLimitException : ClassicException("classic: audio assets exceed requested max bitrate")

/** Pairs a numeric sinf track ID with its raw sinf2 bytes. */
class SinfEntry(val id: Int, val sinf2: ByteArray)

/** Holds the 16-byte AES-128 key and 16-byte IV for a Classic track. */
class TrackKey(val key: ByteArray, val iv: ByteArray)

/** Holds the derived AES-128 key and IV for one Classic media track. */
class TrackKeyMaterial(
    val trackId: Int,
    val track: String,
    val key: ByteArray,
    val iv: ByteArray,
    val steps: Int = 0,
)

/** Describes optional Classic MD5 chunk verification metadata. */
class ChunksInfo(val chunkSize: Int, val hashes: List<String> = emptyList())

/** Represents a parsed Classic non-fragmented asset from subPlaybackDispatch or a remote /classic endpoint. */
class ClassicAsset(
    val flavor: String = "",
    val url: String = "",
    val fileSize: Long = 0L,
    val fileExtension: String = "",
    val kind: String = "",
    val md5: String = "",
    val sinfs: List<SinfEntry> = emptyList(),
    val trackKeys: Map<String, TrackKey> = emptyMap(),
    val chunks: ChunksInfo? = null,
    val metadata: Map<String, Any?> = emptyMap(),
    val artworkUrl: String = "",
) {
    /** HasKeyMaterial reports whether a carries either raw sinf2 entries or pre-derived per-track keys. */
    fun hasKeyMaterial(): Boolean = sinfs.isNotEmpty() || trackKeys.isNotEmpty()

    /** IsVideo reports whether a carries a video stream (music-video or m4v). */
    fun isVideo(): Boolean {
        val ext = fileExtension.trim().lowercase().removePrefix(".")
        val k = kind.trim().lowercase()
        val fl = flavor.trim().lowercase()
        return ext == "m4v" || k.contains("video") || videoFlavorTier.containsKey(fl)
    }

    /** IsAudio reports whether a is a Classic audio-only asset. */
    fun isAudio(): Boolean = !isVideo()

    /** Advertised audio bitrate in bits per second, or 0 when omitted (kbps metadata is normalized). */
    fun bitRate(): Int {
        val raw = anyToInt64(metadata["bitRate"])
        if (raw <= 0) return 0
        return if (raw < 10000) (raw * 1000).toInt() else raw.toInt()
    }

    /** Advertised sample rate in Hz, or 0 when absent. */
    fun sampleRate(): Int {
        val sr = anyToInt64(metadata["sampleRate"])
        return if (sr <= 0) 0 else sr.toInt()
    }

    /** Advertised duration in milliseconds, or 0 when absent. */
    fun durationMS(): Int {
        val ms = anyToInt64(metadata["duration"])
        return if (ms <= 0) 0 else ms.toInt()
    }

    /** Advertised track title from asset metadata, or "" when absent. */
    fun title(): String {
        for (k in listOf("itemName", "songName", "name", "title")) {
            val s = metadata[k] as? String
            if (s != null && s.trim().isNotEmpty()) return s.trim()
        }
        return ""
    }

    fun qualityTier(): String = describeClassicAsset(this).qualityTier
    fun trackKinds(): List<String> = describeClassicAsset(this).tracks
}

/** Summarizes Classic ciphertext integrity checks. */
class ChunkVerificationReport {
    var ok: Boolean = false
    var actualSize: Long = 0L
    var expectedSize: Long = 0L
    var md5Checked: Boolean = false
    var chunksChecked: Int = 0
    val warnings: MutableList<String> = ArrayList()
    val errors: MutableList<String> = ArrayList()
}

/** Summary of a ClassicAsset for variant listing and quality probing. */
class AssetDescription(
    val protocol: String,
    val flavor: String,
    val qualityTier: String,
    val resolution: String,
    val fileSize: Long,
    val fileExtension: String,
    val kind: String,
    val tracks: List<String>,
    val hasChunks: Boolean,
)

internal val videoQualityAliases: Map<String, String> = mapOf(
    "best" to "best", "highest" to "best", "auto" to "best",
    "1080p" to "1080p", "1080" to "1080p", "fhd" to "1080p",
    "720p" to "720p", "720" to "720p", "hdmv" to "720p", "hd" to "720p",
    "480p" to "480p", "480" to "480p",
    "sd" to "sd", "sdmv" to "sd",
)

internal val videoFlavorOrder: Map<String, List<String>> = mapOf(
    "best" to listOf("1080p", "hdmv", "720p", "480p", "sdmv"),
    "1080p" to listOf("1080p", "hdmv", "720p", "480p", "sdmv"),
    "720p" to listOf("hdmv", "720p", "1080p", "480p", "sdmv"),
    "480p" to listOf("480p", "sdmv", "hdmv", "720p", "1080p"),
    "sd" to listOf("sdmv", "480p", "hdmv", "720p", "1080p"),
)

internal val videoFlavorTier: Map<String, String> = mapOf(
    "1080p" to "1080p",
    "hdmv" to "720p",
    "720p" to "720p",
    "480p" to "480p",
    "sdmv" to "sd",
)

internal val audioFlavorOrder: List<String> = listOf("hq", "plus", "lwhq", "aac", "lw", "lq", "slw")

internal fun audioFlavorRank(flavor: String): Int {
    val f = flavor.trim().lowercase()
    val i = audioFlavorOrder.indexOf(f)
    return if (i >= 0) i else audioFlavorOrder.size
}

/** NormalizeVideoQuality normalizes a user-supplied video quality string to a canonical tier. */
fun normalizeVideoQuality(value: String): String {
    val s = value.trim().lowercase()
    if (s.isEmpty()) return "best"
    return videoQualityAliases[s]
        ?: throw ClassicException("classic: invalid video quality \"$value\" (valid: best, 1080p, 720p, 480p, sd)")
}

internal class ResolvedSinf(val id: Int, val track: String, val raw: ByteArray)

internal fun resolveSinfTracks(entries: List<SinfEntry>, isVideo: Boolean): List<ResolvedSinf> {
    val ordered = entries.sortedBy { it.id }
    if (!isVideo && ordered.size == 1) {
        return listOf(ResolvedSinf(ordered[0].id, "audio", ordered[0].sinf2))
    }
    if (ordered.size > 1) {
        val seen = HashSet<UInt>()
        val tts = ArrayList<UInt>()
        var allKnown = true
        for (e in ordered) {
            val (tt, ok) = sinf2TrackType(e.sinf2)
            if (!ok || seen.contains(tt)) { allKnown = false; break }
            seen.add(tt)
            tts.add(tt)
        }
        if (allKnown) {
            return ordered.mapIndexed { i, e -> ResolvedSinf(e.id, ttToTrack.getValue(tts[i]), e.sinf2) }
        }
    }
    val fallback = ArrayList<ResolvedSinf>()
    for (e in ordered) {
        val track = when {
            e.id == 1 && isVideo -> "video"
            e.id == 2 || (e.id == 1 && !isVideo) -> "audio"
            e.id == 3 -> "subtitle"
            else -> continue
        }
        fallback.add(ResolvedSinf(e.id, track, e.sinf2))
    }
    return fallback
}

/** DeriveAssetKeysWithContext derives track keys using an optional instance-scoped seed context. */
fun deriveAssetKeysWithContext(
    sinfs: List<SinfEntry>, isVideo: Boolean, includeSubtitles: Boolean, ctx: ClassicSeedContext?,
): Map<String, TrackKeyMaterial> {
    val valid = sinfs.filter { it.sinf2.isNotEmpty() }
    if (valid.isEmpty()) throw ClassicException("classic: asset contains no sinf2 entries")
    val results = LinkedHashMap<String, TrackKeyMaterial>()
    for (rs in resolveSinfTracks(valid, isVideo)) {
        if (rs.track == "subtitle" && !includeSubtitles) continue
        val tk = deriveTrackKeyIVWithContext(rs.raw, rs.track, ctx)
        results[rs.track] = TrackKeyMaterial(rs.id, rs.track, tk.key, tk.iv, 0)
    }
    if (results.isEmpty()) throw ClassicException("classic: asset had no supported track sinf2 entries")
    return results
}

/** Extracts Classic downloadable assets (URL + sinfs) from a decoded subPlaybackDispatch plist/JSON document. */
fun extractClassicAssets(doc: Map<String, Any?>?): List<ClassicAsset> {
    if (doc == null) return emptyList()
    val songList = doc["songList"] as? List<*> ?: return emptyList()
    if (songList.isEmpty()) return emptyList()
    val first = songList[0] as? Map<*, *> ?: return emptyList()
    val rawAssets = first["assets"] as? List<*> ?: return emptyList()
    if (rawAssets.isEmpty()) return emptyList()
    val out = ArrayList<ClassicAsset>()
    for (rawItem in rawAssets) {
        val item = rawItem as? Map<*, *> ?: continue
        val urlStr = (item["URL"] as? String)?.trim() ?: ""
        if (urlStr.isEmpty()) continue
        val rawSinfs = item["sinfs"] as? List<*> ?: continue
        if (rawSinfs.isEmpty()) continue
        val sinfs = ArrayList<SinfEntry>()
        for (rs in rawSinfs) {
            val sm = rs as? Map<*, *> ?: continue
            val payload = sm["sinf2"] as? ByteArray
            if (payload == null || payload.isEmpty()) continue
            sinfs.add(SinfEntry(anyToInt64(sm["id"]).toInt(), payload.copyOf()))
        }
        if (sinfs.isEmpty()) continue
        val rawMeta = item["metadata"] as? Map<*, *>
        val metaCopy = LinkedHashMap<String, Any?>()
        if (rawMeta != null) for ((k, v) in rawMeta) if (k is String) metaCopy[k] = v
        var chunks: ChunksInfo? = null
        val cm = item["chunks"] as? Map<*, *>
        if (cm != null) {
            val cs = anyToStrictInt64(cm["chunkSize"]).toInt()
            val hashes = ArrayList<String>()
            val rawH = cm["hashes"]
            if (rawH is List<*>) {
                for (h in rawH) if (h is String) hashes.add(h)
            }
            chunks = ChunksInfo(cs, hashes)
        }
        val flavor = item["flavor"] as? String ?: ""
        val ext = metaCopy["fileExtension"] as? String ?: ""
        val kind = metaCopy["kind"] as? String ?: ""
        val md5Str = (item["md5"] as? String ?: "").trim().lowercase()
        val artURL = item["artworkURL"] as? String ?: ""
        out.add(
            ClassicAsset(
                flavor = flavor,
                url = urlStr,
                fileSize = anyToInt64(item["file-size"]),
                fileExtension = ext,
                kind = kind,
                md5 = md5Str,
                sinfs = sinfs,
                chunks = chunks,
                metadata = metaCopy,
                artworkUrl = artURL,
            )
        )
    }
    return out
}

internal fun selectClassicAsset(assets: List<ClassicAsset>, videoQuality: String, preferVideo: Boolean): ClassicAsset {
    if (assets.isEmpty()) throw ClassicException("classic: dispatch response contains no Classic assets")
    if (preferVideo) {
        val videos = assets.filter { it.isVideo() }
        if (videos.isNotEmpty()) {
            val tier = normalizeVideoQuality(videoQuality)
            val byFlavor = HashMap<String, ClassicAsset>()
            for (a in videos) byFlavor[a.flavor.lowercase()] = a
            for (want in videoFlavorOrder.getValue(tier)) {
                val a = byFlavor[want]
                if (a != null) return a
            }
            var best = videos[0]
            for (a in videos.drop(1)) if (a.fileSize > best.fileSize) best = a
            return best
        }
    }
    var candidates = assets
    if (!preferVideo) {
        val audioOnly = assets.filter { it.isAudio() }
        if (audioOnly.isNotEmpty()) candidates = audioOnly
    }
    val byFlavor = HashMap<String, ClassicAsset>()
    for (a in candidates) {
        val key = a.flavor.trim().lowercase()
        val prev = byFlavor[key]
        if (prev == null || a.bitRate() > prev.bitRate() || (a.bitRate() == prev.bitRate() && a.fileSize > prev.fileSize)) {
            byFlavor[key] = a
        }
    }
    for (want in audioFlavorOrder) {
        val a = byFlavor[want]
        if (a != null) return a
    }
    var best = candidates[0]
    for (a in candidates.drop(1)) {
        if (a.bitRate() > best.bitRate() || (a.bitRate() == best.bitRate() && a.fileSize > best.fileSize)) best = a
    }
    return best
}

/**
 * Filters assets to Classic audio entries and orders them from highest to lowest quality
 * (bitrate desc, flavor rank asc, file size desc).
 */
fun orderClassicAudioAssets(assets: List<ClassicAsset>, maxBitRate: Int): List<ClassicAsset> {
    var audio = assets.filter { it.isAudio() && it.url.trim().isNotEmpty() && it.hasKeyMaterial() }.toMutableList()
    if (audio.isEmpty()) throw NoAudioAssetsException()
    if (maxBitRate > 0) {
        val filtered = audio.filter { val br = it.bitRate(); br > 0 && br <= maxBitRate }
        if (filtered.isEmpty()) throw BitRateLimitException()
        audio = filtered.toMutableList()
    }
    return audio.sortedWith(
        compareByDescending<ClassicAsset> { it.bitRate() }
            .thenBy { audioFlavorRank(it.flavor) }
            .thenByDescending { it.fileSize }
    )
}

/** Returns assets in key-derivation fallback order (primary first). */
fun orderClassicAssets(assets: List<ClassicAsset>, videoQuality: String, preferVideo: Boolean): List<ClassicAsset> {
    if (assets.isEmpty()) return emptyList()
    val primary = selectClassicAsset(assets, videoQuality, preferVideo)
    val rest = ArrayList<ClassicAsset>()
    var skipped = false
    for (a in assets) {
        if (!skipped && a.flavor == primary.flavor && a.url == primary.url) {
            skipped = true
            continue
        }
        rest.add(a)
    }
    return listOf(primary) + rest.sortedWith(compareByDescending { it.fileSize })
}

/** Verifies downloaded Classic ciphertext against expected file size, whole-file MD5, and per-chunk MD5 hashes. */
fun verifyClassicChunks(data: ByteArray, chunks: ChunksInfo?, expectedMD5: String, expectedSize: Long): ChunkVerificationReport {
    val report = ChunkVerificationReport()
    report.actualSize = data.size.toLong()
    report.expectedSize = expectedSize
    if (expectedSize > 0 && data.size.toLong() != expectedSize) {
        report.errors.add("file size mismatch: expected $expectedSize bytes, got ${data.size}")
    }
    val cleanMD5 = expectedMD5.trim().lowercase()
    if (cleanMD5.isNotEmpty()) {
        val actual = AmEncoding.toHex(md5(data))
        report.md5Checked = true
        if (actual != cleanMD5) report.errors.add("MD5 mismatch: expected $cleanMD5, got $actual")
    }
    if (chunks != null) {
        if (chunks.chunkSize > 0 && chunks.hashes.isNotEmpty()) {
            val chunkSize = chunks.chunkSize.toLong()
            val totalLen = data.size.toLong()
            for ((idx, expectedHash) in chunks.hashes.withIndex()) {
                val start = idx.toLong() * chunkSize
                if (start >= totalLen) {
                    report.errors.add("missing chunk $idx at offset $start")
                    break
                }
                val end = minOf(start + chunkSize, totalLen)
                val actual = AmEncoding.toHex(md5(data.copyOfRange(start.toInt(), end.toInt())))
                val want = expectedHash.trim().lowercase()
                if (actual != want) {
                    report.errors.add("chunk $idx MD5 mismatch: expected $want, got $actual")
                    break
                }
                report.chunksChecked++
            }
            val covered = chunks.hashes.size.toLong() * chunkSize
            if (covered > 0 && totalLen > covered) {
                val msg = "chunks metadata covers $covered of ${data.size} bytes (${totalLen - covered} trailing bytes unverified by chunk hashes)"
                report.warnings.add(msg)
                if (cleanMD5.isEmpty() && expectedSize <= 0) report.errors.add(msg)
            }
        } else {
            report.warnings.add("chunks metadata incomplete; skipped chunk hash check")
        }
    }
    report.ok = report.errors.isEmpty()
    return report
}

/** Streams input to verify file size, whole-file MD5, and per-chunk MD5 hashes with O(1) memory. */
fun verifyClassicReader(input: AmInputStream, chunks: ChunksInfo?, expectedMD5: String, expectedSize: Long): ChunkVerificationReport {
    val report = ChunkVerificationReport()
    report.expectedSize = expectedSize
    val cleanMD5 = expectedMD5.trim().lowercase()
    val wholeHash = AmCrypto.md5Digest()
    val checkChunks = chunks != null && chunks.chunkSize > 0 && chunks.hashes.isNotEmpty()
    if (chunks != null && !checkChunks) report.warnings.add("chunks metadata incomplete; skipped chunk hash check")

    val chunkHash = AmCrypto.md5Digest()
    var chunkIdx = 0
    var chunkFilled = 0
    var chunkFailed = false
    var chunkSize = 0
    val buf = ByteArray(32 shl 10)
    var totalWritten = 0L
    if (checkChunks) chunkSize = chunks!!.chunkSize

    fun finishChunk() {
        if (!checkChunks || chunkFailed || chunkFilled == 0 || chunkIdx >= chunks!!.hashes.size) return
        val actual = AmEncoding.toHex(chunkHash.digest())
        val want = chunks.hashes[chunkIdx].trim().lowercase()
        if (actual != want) {
            report.errors.add("chunk $chunkIdx MD5 mismatch: expected $want, got $actual")
            chunkFailed = true
            return
        }
        report.chunksChecked++
        chunkIdx++
        chunkFilled = 0
        chunkHash.reset()
    }

    while (true) {
        val n = input.read(buf)
        if (n < 0) break
        if (n > 0) {
            var off = 0
            var remaining = n
            totalWritten += n.toLong()
            if (cleanMD5.isNotEmpty()) wholeHash.update(buf, 0, n)
            if (checkChunks && !chunkFailed) {
                while (remaining > 0 && chunkIdx < chunks!!.hashes.size) {
                    val take = minOf(remaining, chunkSize - chunkFilled)
                    chunkHash.update(buf, off, take)
                    chunkFilled += take
                    off += take
                    remaining -= take
                    if (chunkFilled == chunkSize) {
                        finishChunk()
                        if (chunkFailed) break
                    }
                }
            }
        }
    }
    report.actualSize = totalWritten
    if (expectedSize > 0 && totalWritten != expectedSize) {
        report.errors.add("file size mismatch: expected $expectedSize bytes, got $totalWritten")
    }
    if (cleanMD5.isNotEmpty()) {
        val actual = AmEncoding.toHex(wholeHash.digest())
        report.md5Checked = true
        if (actual != cleanMD5) report.errors.add("MD5 mismatch: expected $cleanMD5, got $actual")
    }
    if (checkChunks && !chunkFailed) {
        if (chunkFilled > 0) finishChunk()
        if (!chunkFailed && chunkIdx < chunks!!.hashes.size) {
            report.errors.add("missing chunk $chunkIdx at offset ${chunkIdx.toLong() * chunkSize.toLong()}")
        } else if (!chunkFailed) {
            val covered = chunks.hashes.size.toLong() * chunkSize.toLong()
            if (covered > 0 && totalWritten > covered) {
                val msg = "chunks metadata covers $covered of $totalWritten bytes (${totalWritten - covered} trailing bytes unverified by chunk hashes)"
                report.warnings.add(msg)
                if (cleanMD5.isEmpty() && expectedSize.toLong() <= 0L) report.errors.add(msg)
            }
        }
    }
    report.ok = report.errors.isEmpty()
    return report
}

/** Returns a structured summary including canonical quality tier, metadata resolution, and track kinds. */
fun describeClassicAsset(asset: ClassicAsset): AssetDescription {
    var tier = asset.flavor.trim()
    if (tier.isEmpty()) tier = "classic"
    val mapped = videoFlavorTier[tier.lowercase()]
    if (mapped != null) tier = mapped
    val res = metadataResolution(asset.metadata)
    val tracks = ArrayList<String>()
    if (asset.sinfs.isEmpty() && asset.trackKeys.isNotEmpty()) {
        for (canonical in listOf("video", "audio", "subtitle")) {
            if (asset.trackKeys.containsKey(canonical)) tracks.add(canonical)
        }
        val extras = asset.trackKeys.keys.filter { it != "video" && it != "audio" && it != "subtitle" && it != "" }.sorted()
        tracks.addAll(extras)
    } else {
        val resolved = resolveSinfTracks(asset.sinfs, asset.isVideo())
        val rank = mapOf("video" to 0, "audio" to 1, "subtitle" to 2)
        val sorted = resolved.sortedBy { rank[it.track] ?: 99 }
        for (r in sorted) tracks.add(r.track)
    }
    var ext = asset.fileExtension
    if (ext.isEmpty()) ext = if (asset.isVideo()) "m4v" else "m4a"
    return AssetDescription(
        protocol = "classic",
        flavor = asset.flavor,
        qualityTier = tier,
        resolution = res,
        fileSize = asset.fileSize,
        fileExtension = ext,
        kind = asset.kind,
        tracks = tracks,
        hasChunks = asset.chunks != null,
    )
}

internal fun anyToStrictInt64(v: Any?): Long = when (v) {
    is Int -> v.toLong()
    is Long -> v
    is Short -> v.toLong()
    is Byte -> v.toLong()
    else -> 0L
}

internal fun anyToInt64(v: Any?): Long = when (v) {
    is Int -> v.toLong()
    is Long -> v
    is Short -> v.toLong()
    is Byte -> v.toLong()
    is Float -> v.toLong()
    is Double -> v.toLong()
    is String -> v.trim().toLongOrNull() ?: 0L
    else -> 0L
}

internal fun metadataResolution(meta: Map<String, Any?>): String {
    var w = anyToInt64(meta["width"])
    if (w <= 0) w = anyToInt64(meta["videoWidth"])
    var h = anyToInt64(meta["height"])
    if (h <= 0) h = anyToInt64(meta["videoHeight"])
    return if (w > 0 && h > 0) "${w}x${h}" else ""
}
