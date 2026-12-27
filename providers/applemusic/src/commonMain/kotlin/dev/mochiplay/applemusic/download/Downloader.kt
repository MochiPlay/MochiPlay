package dev.mochiplay.applemusic.download

import dev.mochiplay.applemusic.cdnhttp.SegmentedDownloader
import dev.mochiplay.applemusic.cdnhttp.SegmentedOptions
import dev.mochiplay.applemusic.internal.platform.AmFile
import dev.mochiplay.applemusic.internal.platform.AmFileInputStream
import dev.mochiplay.applemusic.internal.platform.AmRandomAccessFile
import dev.mochiplay.applemusic.internal.platform.use
import dev.mochiplay.applemusic.mp4.Mp4FileIo
import dev.mochiplay.applemusic.playback.QualityTier

data class DownloadTarget(
    val path: String,
    val overwrite: Boolean = false,
)

data class DownloadResult(
    val path: String,
    val bytes: Long,
    val actualQuality: QualityTier = QualityTier.HIGH,
    val codec: String = "",
)

/**
 * Atomic file & media downloader matching `download/{file,music_video,native}.go`.
 * Stages writes beside destination and installs only on complete success.
 */
class MediaDownloader(private val segmented: SegmentedDownloader) {
    suspend fun downloadFile(
        url: String,
        target: DownloadTarget,
        headers: Map<String, String> = emptyMap(),
        options: SegmentedOptions = SegmentedOptions(),
        actualQuality: QualityTier = QualityTier.HIGH,
        codec: String = "",
    ): DownloadResult {
        val dest = AmFile(target.path)
        if (dest.exists() && !target.overwrite) {
            throw IllegalStateException("download: destination already exists: ${dest.path}")
        }
        val parent = dest.absoluteFile.parentFile
        if (parent != null && !parent.exists()) {
            check(parent.mkdirs() || parent.isDirectory()) { "Cannot create output directory: ${parent.path}" }
        }
        val tmp = AmFile(parent ?: AmFile("."), ".${dest.name}.part")
        var written = 0L
        try {
            AmRandomAccessFile(tmp, "rw").use { raf ->
                raf.setLength(0L)
                segmented.downloadAll(url, options, headers) { offset, bytes ->
                    raf.seek(offset)
                    raf.write(bytes)
                    written = maxOf(written, offset + bytes.size.toLong())
                }
                raf.flush()
            }
            Mp4FileIo.writeAtomic(dest) { out ->
                AmFileInputStream(tmp).use { input ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf, 0, buf.size)
                        if (n < 0) break
                        out.write(buf, 0, n)
                    }
                }
            }
            return DownloadResult(
                path = dest.absolutePath,
                bytes = dest.length().takeIf { it > 0L } ?: written,
                actualQuality = actualQuality,
                codec = codec,
            )
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }
}
