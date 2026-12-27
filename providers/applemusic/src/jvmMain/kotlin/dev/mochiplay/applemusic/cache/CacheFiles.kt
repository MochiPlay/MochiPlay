package dev.mochiplay.applemusic.cache

import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** A flat, owner-coordinated directory. The matcher must exclude temporary files. */
class CacheFiles(private val dir: File, private val match: (String) -> Boolean) {
    constructor(dir: String, match: (String) -> Boolean) : this(File(dir), match)

    suspend fun usage(): Usage = scan(false)
    suspend fun clear(): Usage = scan(true)

    private suspend fun scan(remove: Boolean): Usage = withContext(Dispatchers.IO) {
        if (dir.path.isEmpty() || !dir.exists()) return@withContext Usage()
        val root = dir.absoluteFile.normalize()
        if (!root.isDirectory || root.parentFile == null || root.canonicalFile != root) {
            throw IOException("Expected a dedicated cache directory without links")
        }
        val files = root.listFiles() ?: throw IOException("Cannot list cache directory")
        var usage = Usage()
        for (file in files) {
            ensureActive()
            if (!match(file.name) || !file.isFile || file.canonicalFile != file) continue
            val bytes = file.length()
            if (remove && !file.delete()) {
                if (!file.exists()) continue
                throw CacheFileException(usage)
            }
            usage += Usage(files = 1, bytes = bytes)
        }
        usage
    }
}

class CacheFileException(val partial: Usage) : IOException("Cannot delete cache file")
