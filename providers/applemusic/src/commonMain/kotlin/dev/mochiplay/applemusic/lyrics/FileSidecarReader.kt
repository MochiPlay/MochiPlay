package dev.mochiplay.applemusic.lyrics

import dev.mochiplay.applemusic.internal.platform.AmFile
import dev.mochiplay.applemusic.internal.platform.AmFileInputStream
import dev.mochiplay.applemusic.internal.platform.use
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext

/**
 * Cross-platform filesystem implementation of [SidecarReader] with strict size bounds
 * and directory guards. Mirrors `lyrics/read.go` in the reference SDK.
 */
object FileSidecarReader : SidecarReader {
    override suspend fun read(path: String, limit: Int): ByteArray? = withContext(Dispatchers.IO) {
        if (path.isBlank() || limit <= 0) return@withContext null
        val file = AmFile(path)
        if (!file.exists() || !file.isFile()) return@withContext null
        val len = file.length()
        if (len <= 0L || len > limit.toLong()) return@withContext null
        val out = ByteArray(len.toInt())
        try {
            AmFileInputStream(file).use { input ->
                var offset = 0
                while (offset < out.size) {
                    val n = input.read(out, offset, out.size - offset)
                    if (n < 0) break
                    offset += n
                }
                if (offset == out.size) out else out.copyOf(offset)
            }
        } catch (_: Throwable) {
            null
        }
    }
}

/** Convenience overload that defaults [reader] to [FileSidecarReader]. */
suspend fun readPlaybackFromDisk(
    id: String,
    paths: List<String> = emptyList(),
    language: String = "",
    catalog: (suspend (String) -> String)? = null,
): List<ResolvedLine> = readPlayback(
    id = id,
    paths = paths,
    language = language,
    reader = FileSidecarReader,
    catalog = catalog,
)
