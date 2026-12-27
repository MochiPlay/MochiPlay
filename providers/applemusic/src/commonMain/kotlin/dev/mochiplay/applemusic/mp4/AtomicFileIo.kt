package dev.mochiplay.applemusic.mp4

import dev.mochiplay.applemusic.internal.platform.AmFile
import dev.mochiplay.applemusic.internal.platform.AmFileInputStream
import dev.mochiplay.applemusic.internal.platform.AmFileOutputStream
import dev.mochiplay.applemusic.internal.platform.AmOutputStream
import dev.mochiplay.applemusic.internal.platform.AmRandomAccessFile
import dev.mochiplay.applemusic.internal.platform.amNanoTime
import dev.mochiplay.applemusic.internal.platform.use

/**
 * Streaming file I/O and atomic commit helpers for large MP4/M4A files.
 * Mirrors `mp4/{audio_edit,alacfix}.go`.
 */
object Mp4FileIo {
    private const val STREAM_BUFFER_BYTES = 64 * 1024

    fun readBoxHeader(raf: AmRandomAccessFile, offset: Long, fileSize: Long): BoxRange? {
        if (offset < 0L || offset + 8L > fileSize) return null
        raf.seek(offset)
        val size32 = raf.readInt().toLong() and 0xFFFF_FFFFL
        val typeBytes = ByteArray(4)
        raf.readFully(typeBytes)
        var headerLen = 8L
        val totalSize = when (size32) {
            0L -> fileSize - offset
            1L -> {
                if (offset + 16L > fileSize) return null
                headerLen = 16L
                val hi = raf.readInt().toLong() and 0xFFFF_FFFFL
                val lo = raf.readInt().toLong() and 0xFFFF_FFFFL
                (hi shl 32) or lo
            }
            else -> size32
        }
        if (totalSize < headerLen || offset + totalSize > fileSize) return null
        return BoxRange(start = offset, body = offset + headerLen, end = offset + totalSize)
    }

    fun copyRange(src: AmRandomAccessFile, srcOffset: Long, length: Long, dst: AmOutputStream) {
        src.seek(srcOffset)
        val buf = ByteArray(STREAM_BUFFER_BYTES)
        var remaining = length
        while (remaining > 0L) {
            val want = minOf(buf.size.toLong(), remaining).toInt()
            val n = src.read(buf, 0, want)
            if (n < 0) break
            dst.write(buf, 0, n)
            remaining -= n
        }
    }

    /** Atomically writes [writer] output into [target] via a sibling temp file + flush + rename. */
    fun writeAtomic(target: AmFile, writer: (AmOutputStream) -> Unit) {
        val parent = target.absoluteFile.parentFile
        if (parent != null && !parent.exists()) {
            check(parent.mkdirs() || parent.isDirectory()) { "Cannot create directory: ${parent.path}" }
        }
        val tmp = AmFile(parent ?: AmFile("."), ".${target.name}.${amNanoTime()}.tmp")
        try {
            AmFileOutputStream(tmp).use { out ->
                writer(out)
                out.sync()
            }
            if (!tmp.renameTo(target)) {
                if (target.exists() && target.delete() && tmp.renameTo(target)) return
                AmFileInputStream(tmp).use { input ->
                    AmFileOutputStream(target).use { out ->
                        val buf = ByteArray(STREAM_BUFFER_BYTES)
                        while (true) {
                            val n = input.read(buf, 0, buf.size)
                            if (n < 0) break
                            out.write(buf, 0, n)
                        }
                        out.sync()
                    }
                }
                tmp.delete()
            }
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }

    /** Rewrites top-level boxes streamingly, allowing [moovTransform] to update `moov` cleanly. */
    fun editMoovAtomic(input: AmFile, output: AmFile, moovTransform: (ByteArray) -> ByteArray) {
        val size = input.length()
        AmRandomAccessFile(input, "r").use { raf ->
            val boxes = mutableListOf<Pair<String, BoxRange>>()
            var pos = 0L
            while (pos + 8L <= size) {
                val range = readBoxHeader(raf, pos, size) ?: break
                raf.seek(pos + 4L)
                val typeBuf = ByteArray(4)
                raf.readFully(typeBuf)
                boxes.add(typeBuf.decodeToString() to range)
                pos = range.end
            }
            writeAtomic(output) { out ->
                for ((type, range) in boxes) {
                    if (type == "moov") {
                        val moovLen = (range.end - range.start).toInt()
                        val raw = ByteArray(moovLen)
                        raf.seek(range.start)
                        raf.readFully(raw)
                        out.write(moovTransform(raw))
                    } else {
                        copyRange(raf, range.start, range.end - range.start, out)
                    }
                }
            }
        }
    }
}
