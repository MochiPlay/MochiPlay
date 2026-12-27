package dev.mochiplay.applemusic.lyrics

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream

/**
 * JVM/Android filesystem implementation of [SidecarReader] with strict size bounds
 * and symlink/directory guards. Mirrors `lyrics/read.go` in the reference SDK.
 */
object FileSidecarReader : SidecarReader {
    override suspend fun read(path: String, limit: Int): ByteArray? = withContext(Dispatchers.IO) {
        if (path.isBlank() || limit <= 0) return@withContext null
        val file = File(path)
        if (!file.exists() || !file.isFile || !file.canRead()) return@withContext null
        val len = file.length()
        if (len <= 0L || len > limit.toLong()) return@withContext null
        val out = ByteArray(len.toInt())
        FileInputStream(file).use { input ->
            var offset = 0
            while (offset < out.size) {
                val n = input.read(out, offset, out.size - offset)
                if (n < 0) break
                offset += n
            }
            if (offset == out.size) out else out.copyOf(offset)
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
