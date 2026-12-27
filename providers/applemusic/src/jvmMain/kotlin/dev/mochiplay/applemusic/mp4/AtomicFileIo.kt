package dev.mochiplay.applemusic.mp4

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile

/**
 * Streaming file I/O and atomic commit helpers for large MP4/M4A files on JVM/Android
 * (avoids loading entire tracks into ByteArray). Mirrors `mp4/{audio_edit,alacfix}.go`.
 */
object Mp4FileIo {
    private const val STREAM_BUFFER_BYTES = 64 * 1024

    fun readBoxHeader(raf: RandomAccessFile, offset: Long, fileSize: Long): BoxRange? {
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
                raf.readLong()
            }
            else -> size32
        }
        if (totalSize < headerLen || offset + totalSize > fileSize) return null
        return BoxRange(start = offset, body = offset + headerLen, end = offset + totalSize)
    }

    fun copyRange(src: RandomAccessFile, srcOffset: Long, length: Long, dst: FileOutputStream) {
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

    /** Atomically writes [writer] output into [target] via a sibling temp file + fsync + rename. */
    fun writeAtomic(target: File, writer: (FileOutputStream) -> Unit) {
        val parent = target.absoluteFile.parentFile
        if (parent != null && !parent.exists()) {
            check(parent.mkdirs() || parent.isDirectory) { "Cannot create directory: ${parent.path}" }
        }
        val tmp = File(parent, ".${target.name}.${System.nanoTime()}.tmp")
        try {
            FileOutputStream(tmp).use { out ->
                writer(out)
                out.fd.sync()
            }
            if (!tmp.renameTo(target)) {
                if (target.exists() && target.delete() && tmp.renameTo(target)) return
                FileInputStream(tmp).use { input ->
                    FileOutputStream(target).use { out ->
                        input.copyTo(out, STREAM_BUFFER_BYTES)
                        out.fd.sync()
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
    fun editMoovAtomic(input: File, output: File, moovTransform: (ByteArray) -> ByteArray) {
        val size = input.length()
        RandomAccessFile(input, "r").use { raf ->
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
