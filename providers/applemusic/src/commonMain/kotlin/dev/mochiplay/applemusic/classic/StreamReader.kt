package dev.mochiplay.applemusic.classic

import dev.mochiplay.applemusic.internal.platform.AmLock
import dev.mochiplay.applemusic.internal.platform.amAsciiBytes
import dev.mochiplay.applemusic.internal.platform.amHex
import dev.mochiplay.applemusic.internal.platform.amHexUpper
import dev.mochiplay.applemusic.internal.platform.amLatin1String
import dev.mochiplay.applemusic.internal.platform.amSynchronized

import dev.mochiplay.applemusic.internal.platform.AmByteArrayOutputStream
import dev.mochiplay.applemusic.internal.platform.AmEOFException
import dev.mochiplay.applemusic.internal.platform.AmRandomAccessFile

internal const val DEFAULT_INITIAL_PROBE_BYTES: Long = 256L shl 10
internal const val DEFAULT_RANDOM_BLOCK_SIZE: Long = 512L shl 10
internal const val DEFAULT_MAX_CACHED_BLOCKS = 16
internal const val DEFAULT_MAX_RANDOM_FETCH: Long = 64L shl 20
internal const val MAX_TOP_LEVEL_BOX_SCANS = 1024

/**
 * Fetches arbitrary byte ranges from a Classic MP4 container (for example an Apple CDN HTTP Range client
 * or local file reader). Implementations must return up to [length] bytes and throw [AmEOFException]
 * when the range starts at or beyond the end of the container.
 */
fun interface RangeSource {
    @Throws(AmEOFException::class)
    fun readRange(offset: Long, length: Long): ByteArray
}

/** Adapter interface for random-access byte reads (Kotlin counterpart of Go io.ReaderAt). */
fun interface ReaderAt {
    /** Reads up to buf.size bytes at offset; returns bytes read or -1 at EOF. */
    fun readAt(buf: ByteArray, offset: Long): Int
}

internal class ReaderAtRangeSource(private val r: ReaderAt) : RangeSource {
    override fun readRange(offset: Long, length: Long): ByteArray {
        if (offset < 0 || length < 0) throw ClassicException("classic: invalid range [$offset, +$length)")
        if (length == 0L) return ByteArray(0)
        if (length > Int.MAX_VALUE) throw ClassicException("classic: invalid range [$offset, +$length)")
        val buf = ByteArray(length.toInt())
        val n = r.readAt(buf, offset)
        if (n < 0) throw AmEOFException("EOF at $offset")
        return if (n == buf.size) buf else buf.copyOf(n)
    }
}

fun readerAtSource(r: ReaderAt?): RangeSource? = if (r == null) null else ReaderAtRangeSource(r)

/** Creates a RangeSource over an in-memory byte array. */
fun byteArrayRangeSource(data: ByteArray): RangeSource = RangeSource { offset, length ->
    if (offset < 0 || offset >= data.size.toLong()) throw AmEOFException("EOF at $offset")
    val end = minOf(offset + length, data.size.toLong())
    data.copyOfRange(offset.toInt(), end.toInt())
}

/** Configures [openRandomAccess]. */
class RandomAccessOptions(
    val initialProbeBytes: Long = 0L,
    val maxMoovBytes: Long = 0L,
    val blockSize: Long = 0L,
    val maxCachedBlocks: Int = 0,
    val maxFetchBytes: Long = 0L,
    val keepEncryptedBoxes: Boolean = false,
)

internal class PatchedRegion(val start: Long, val end: Long, val data: ByteArray)

internal class ClassicHeaderLayout(
    var ftypStart: Long, var ftypBytes: ByteArray?, var moovStart: Long, var moovBytes: ByteArray,
    var headFaststart: Boolean,
)

internal fun readRangeExact(src: RangeSource, fileSize: Long, offset: Long, length: Long): ByteArray {
    if (offset < 0 || length < 0 || offset > fileSize || length > fileSize - offset) {
        throw ClassicException("classic: range [$offset, +$length) out of container bounds (size=$fileSize)")
    }
    if (length == 0L) return ByteArray(0)
    val out = AmByteArrayOutputStream(if (length <= Int.MAX_VALUE) length.toInt() else 8192)
    var cur = offset
    var rem = length
    while (rem > 0) {
        val chunk0 = src.readRange(cur, rem)
        if (chunk0.isEmpty()) throw AmEOFException("unexpected EOF at $cur")
        val chunk = if (chunk0.size.toLong() > rem) chunk0.copyOf(rem.toInt()) else chunk0
        out.write(chunk)
        cur += chunk.size
        rem -= chunk.size
    }
    val result = out.toByteArray()
    if (result.size.toLong() < length) throw AmEOFException("unexpected EOF")
    return result
}

internal fun locateClassicHeaders(
    src: RangeSource?, fileSize: Long, initialProbeBytesIn: Long, maxMoovBytesIn: Long,
): ClassicHeaderLayout {
    if (src == null) throw ClassicException("classic: nil RangeSource")
    if (fileSize <= 0L) throw ClassicException("classic: invalid container size $fileSize")
    val initialProbeBytes = if (initialProbeBytesIn <= 0L) DEFAULT_INITIAL_PROBE_BYTES else initialProbeBytesIn
    val maxMoovBytes = if (maxMoovBytesIn <= 0L) DEFAULT_MAX_MOOV_BYTES else maxMoovBytesIn
    val probeLen = minOf(initialProbeBytes, fileSize)
    val prefix = try {
        readRangeExact(src, fileSize, 0L, probeLen)
    } catch (e: Exception) {
        throw ClassicException("classic: probe header: ${e.message}")
    }
    fun readSpan(off: Long, n: Long): ByteArray {
        if (off >= 0 && off + n <= prefix.size.toLong()) {
            return prefix.copyOfRange(off.toInt(), (off + n).toInt())
        }
        if (off >= 0 && off < prefix.size.toLong() && off + n > prefix.size.toLong()) {
            val have = prefix.size.toLong() - off
            val tail = readRangeExact(src, fileSize, prefix.size.toLong(), n - have)
            val out = ByteArray(n.toInt())
            prefix.copyInto(out, 0, off.toInt(), prefix.size)
            tail.copyInto(out, have.toInt())
            return out
        }
        return readRangeExact(src, fileSize, off, n)
    }
    val layout = ClassicHeaderLayout(-1L, null, -1L, ByteArray(0), false)
    var pos = 0L
    var sawMdat = false
    var scans = 0
    while (pos + 8 <= fileSize && scans < MAX_TOP_LEVEL_BOX_SCANS) {
        scans++
        val hdrLen = if (pos + 16 <= fileSize) 16L else 8L
        val hdr = try {
            readSpan(pos, hdrLen)
        } catch (e: Exception) {
            throw ClassicException("classic: read top-level box header at $pos: ${e.message}")
        }
        var sz = hdr.be32(0).toULong()
        val typ = amLatin1String(hdr, 4, 4)
        var minHdr = 8uL
        if (sz == 1uL) {
            if (hdr.size < 16) throw ClassicException("classic: truncated 64-bit box header \"$typ\" at $pos")
            sz = hdr.be64(8)
            minHdr = 16uL
        } else if (sz == 0uL) {
            sz = (fileSize - pos).toULong()
        }
        if (sz < minHdr || sz > (fileSize - pos).toULong()) {
            throw ClassicException("classic: invalid top-level box \"$typ\" size $sz at $pos (fileSize=$fileSize)")
        }
        val boxSize = sz.toLong()
        when (typ) {
            "ftyp" -> if (layout.ftypBytes == null && boxSize <= maxMoovBytes) {
                val b = try { readSpan(pos, boxSize) } catch (e: Exception) {
                    throw ClassicException("classic: read ftyp: ${e.message}")
                }
                layout.ftypStart = pos
                layout.ftypBytes = b
            }
            "mdat" -> sawMdat = true
            "moov" -> {
                if (boxSize > maxMoovBytes) throw ClassicException("classic: moov size $boxSize exceeds limit $maxMoovBytes")
                val b = try { readSpan(pos, boxSize) } catch (e: Exception) {
                    throw ClassicException("classic: read moov: ${e.message}")
                }
                layout.moovStart = pos
                layout.moovBytes = b
                layout.headFaststart = !sawMdat
                return layout
            }
        }
        pos += boxSize
    }
    throw ClassicException("classic: no moov box in classic media container")
}

/**
 * On-demand, byte-exact cleartext random access over a Classic FairPlay encrypted MP4/M4V/M4P container
 * backed by a [RangeSource]. Thread-safe.
 */
class RandomAccessReader internal constructor(
    private val src: RangeSource,
    private val fileSize: Long,
    private val blockSize: Long,
    private val maxBlocks: Int,
    private val maxFetchBytes: Long,
    private val samples: List<StreamSample>,
    private val patched: List<PatchedRegion>,
    private val trackCodecs: Map<String, List<String>>,
    private val headFaststart: Boolean,
) {
    private val lock = AmLock()
    private val cache = LinkedHashMap<Long, ByteArray>()

    /** Exact cleartext container size in bytes. */
    fun size(): Long = fileSize
    val Size: Long get() = fileSize

    /** Whether the container places moov before mdat. */
    fun headFaststart(): Boolean = headFaststart
    val HeadFaststart: Boolean get() = headFaststart

    /** Copy of the decrypted container's track codec tags grouped by handler. */
    fun trackCodecs(): Map<String, List<String>> {
        val out = LinkedHashMap<String, List<String>>()
        for ((k, v) in trackCodecs) out[k] = v.toList()
        return out
    }

    /** Reads up to [length] cleartext bytes starting at [offset]; returns an empty array at/after EOF. */
    @Throws(AmEOFException::class)
    fun readAt(offset: Long, length: Int): ByteArray {
        if (offset < 0) throw ClassicException("classic: negative offset")
        if (length < 0) throw ClassicException("classic: negative length")
        if (length == 0 || offset >= fileSize) return ByteArray(0)
        val dest = ByteArray(length)
        val n = readAt(dest, offset)
        return if (n == length) dest else dest.copyOf(n)
    }

    /**
     * Reads into [dest] starting at [offset]. Returns the number of bytes read (0 at/after EOF).
     * Callers at EOF observe fewer bytes than requested.
     */
    @Throws(AmEOFException::class)
    fun readAt(dest: ByteArray, offset: Long): Int {
        if (offset < 0) throw ClassicException("classic: negative offset")
        if (dest.isEmpty()) return 0
        if (offset >= fileSize) return 0
        var want = dest.size.toLong()
        if (offset + want > fileSize) want = fileSize - offset
        // Fast path: header reads entirely inside patched ftyp/moov avoid block cache/upstream.
        if (copyIfFullyPatched(dest, offset, want.toInt())) return want.toInt()
        var written = 0L
        while (written < want) {
            val cur = offset + written
            val blkIdx = cur / blockSize
            val blkStart = blkIdx * blockSize
            val blk = getBlock(blkIdx)
            val rel = (cur - blkStart).toInt()
            val avail = (blk.size - rel).toLong()
            if (avail <= 0) throw AmEOFException("unexpected EOF in block")
            var take = want - written
            if (take > avail) take = avail
            blk.copyInto(dest, written.toInt(), rel, rel + take.toInt())
            written += take
        }
        return written.toInt()
    }

    private fun copyIfFullyPatched(dst: ByteArray, off: Long, len: Int): Boolean {
        val end = off + len
        var cur = off
        for (reg in patched) {
            if (reg.end <= cur) continue
            if (reg.start > cur) return false
            var takeEnd = reg.end
            if (takeEnd > end) takeEnd = end
            reg.data.copyInto(dst, (cur - off).toInt(), (cur - reg.start).toInt(), (takeEnd - reg.start).toInt())
            cur = takeEnd
            if (cur >= end) return true
        }
        return cur >= end
    }

    private fun getBlock(blkIdx: Long): ByteArray {
        amSynchronized(lock) {
            val cached = cache.remove(blkIdx)
            if (cached != null) {
                cache[blkIdx] = cached
                return cached
            }
        }
        val blkStart = blkIdx * blockSize
        var blkEnd = blkStart + blockSize
        if (blkEnd > fileSize) blkEnd = fileSize
        val blk = loadDecryptedWindow(blkStart, blkEnd)
        amSynchronized(lock) {
            val existing = cache.remove(blkIdx)
            if (existing != null) {
                cache[blkIdx] = existing
                return existing
            }
            cache[blkIdx] = blk
            while (cache.size > maxBlocks) {
                val eldest = cache.keys.firstOrNull() ?: break
                cache.remove(eldest)
            }
        }
        return blk
    }

    private fun loadDecryptedWindow(winStart: Long, winEnd: Long): ByteArray {
        // First sample with offset+size > winStart
        var lo = 0
        var hi0 = samples.size
        while (lo < hi0) {
            val mid = (lo + hi0) ushr 1
            val s = samples[mid]
            if (s.offset + s.size > winStart) hi0 = mid else lo = mid + 1
        }
        val firstOverlap = lo
        // First sample with offset >= winEnd
        var lo2 = 0
        var hi2 = samples.size
        while (lo2 < hi2) {
            val mid = (lo2 + hi2) ushr 1
            if (samples[mid].offset >= winEnd) hi2 = mid else lo2 = mid + 1
        }
        val hi = lo2
        var fetchStart = winStart
        var fetchEnd = winEnd
        if (firstOverlap < hi) {
            if (samples[firstOverlap].offset < fetchStart) fetchStart = samples[firstOverlap].offset
            val last = samples[hi - 1]
            val lastEnd = last.offset + last.size
            if (lastEnd > fetchEnd) fetchEnd = lastEnd
        }
        if (fetchEnd - fetchStart > maxFetchBytes) {
            throw ClassicException("classic: aligned window [$fetchStart,$fetchEnd) (${fetchEnd - fetchStart} bytes) exceeds fetch limit $maxFetchBytes")
        }
        val raw = readRangeExact(src, fileSize, fetchStart, fetchEnd - fetchStart)
        for (i in firstOverlap until hi) {
            val s = samples[i]
            val rel = (s.offset - fetchStart).toInt()
            val sampleBuf = raw.copyOfRange(rel, rel + s.size.toInt())
            decryptStreamSampleInPlace(sampleBuf, s.cipher)
            sampleBuf.copyInto(raw, rel)
        }
        val out: ByteArray = if (winStart == fetchStart && winEnd == fetchEnd) {
            raw
        } else {
            raw.copyOfRange((winStart - fetchStart).toInt(), (winEnd - fetchStart).toInt())
        }
        // Overlay patched header regions intersecting [winStart, winEnd).
        for (reg in patched) {
            if (reg.end <= winStart || reg.start >= winEnd) continue
            val ovStart = maxOf(reg.start, winStart)
            val ovEnd = minOf(reg.end, winEnd)
            reg.data.copyInto(out, (ovStart - winStart).toInt(), (ovStart - reg.start).toInt(), (ovEnd - reg.start).toInt())
        }
        return out
    }

    /** Returns a seekable cursor over this reader (counterpart of NewReadSeeker / io.ReadSeeker). */
    fun newReadSeeker(): RandomAccessCursor = RandomAccessCursor(this)

    /** Convenience: reads the entire cleartext container. */
    fun readAll(): ByteArray {
        val out = AmByteArrayOutputStream(fileSize.toInt())
        val cursor = newReadSeeker()
        val buf = ByteArray(64 shl 10)
        while (true) {
            val n = cursor.read(buf)
            if (n <= 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
}

/** Seekable cursor over [RandomAccessReader] with io.SeekStart/Current/End constants. */
class RandomAccessCursor internal constructor(private val r: RandomAccessReader) {
    var pos: Long = 0L
        private set
    fun read(dest: ByteArray): Int {
        val n = r.readAt(dest, pos)
        pos += n.toLong()
        return n
    }
    fun seek(offset: Long, whence: Int): Long {
        val base = when (whence) {
            SEEK_START -> 0L
            SEEK_CURRENT -> pos
            SEEK_END -> r.size()
            else -> throw ClassicException("classic: invalid seek whence")
        }
        val next = base + offset
        if (next < 0) throw ClassicException("classic: negative seek position")
        pos = next
        return next
    }
    companion object {
        const val SEEK_START = 0
        const val SEEK_CURRENT = 1
        const val SEEK_END = 2
    }
}

/** Probes ftyp/moov headers from src, builds the per-sample decryption index, and patches clear header metadata in memory. */
fun openRandomAccess(
    src: RangeSource, fileSize: Long, keysByTrack: Map<String, TrackKey>,
    opts: RandomAccessOptions = RandomAccessOptions(),
): RandomAccessReader {
    val layout = locateClassicHeaders(src, fileSize, opts.initialProbeBytes, opts.maxMoovBytes)
    val plan = buildStreamDecryptionPlan(layout.moovBytes, keysByTrack, fileSize.toULong())
    val moovPatched = layout.moovBytes.copyOf()
    var ftypPatched: ByteArray? = layout.ftypBytes?.copyOf()
    if (!opts.keepEncryptedBoxes) {
        patchClassicCodecBoxes(moovPatched, null, plan.decryptedTrackStarts)
        if (plan.hasAudio && ftypPatched != null) patchClassicFtyp(ftypPatched)
    }
    val patched = ArrayList<PatchedRegion>()
    if (ftypPatched != null && layout.ftypStart >= 0) {
        patched.add(PatchedRegion(layout.ftypStart, layout.ftypStart + ftypPatched.size, ftypPatched))
    }
    patched.add(PatchedRegion(layout.moovStart, layout.moovStart + moovPatched.size, moovPatched))
    patched.sortBy { it.start }
    for (s in plan.samples) {
        if (s.offset < 0 || s.size < 0 || s.offset > fileSize || s.size > fileSize - s.offset) {
            throw ClassicException("classic: sample [${s.offset},+${s.size}) out of container bounds (size=$fileSize)")
        }
        val sEnd = s.offset + s.size
        for (reg in patched) {
            if (s.size > 0 && s.offset < reg.end && sEnd > reg.start) {
                throw ClassicException("classic: sample [${s.offset},+${s.size}) overlaps header region [${reg.start},${reg.end})")
            }
        }
    }
    val blockSize = if (opts.blockSize <= 0L) DEFAULT_RANDOM_BLOCK_SIZE else opts.blockSize
    val maxBlocks = if (opts.maxCachedBlocks <= 0) DEFAULT_MAX_CACHED_BLOCKS else opts.maxCachedBlocks
    var maxFetch = opts.maxFetchBytes
    if (maxFetch <= 0L) {
        maxFetch = DEFAULT_MAX_RANDOM_FETCH
        if (blockSize * 4 > maxFetch) maxFetch = blockSize * 4
    }
    return RandomAccessReader(
        src, fileSize, blockSize, maxBlocks, maxFetch, plan.samples, patched,
        inspectTrackCodecs(moovPatched), layout.headFaststart,
    )
}
