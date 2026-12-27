package dev.mochiplay.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.util.UUID

internal actual fun openDisplayStorage(filesDir: String, provider: String): DisplayStorage =
    FileDisplayStorage(File(filesDir, "display-cache/${fileId(provider)}"))

// Keep account IDs, search text, cursors and arbitrary path characters out of filenames.
private fun fileId(value: String) = UUID.nameUUIDFromBytes(value.encodeToByteArray()).toString()
private const val ENTRY_BYTES = 1024 * 1024
private const val MEMORY_BYTES = 4 * ENTRY_BYTES
private const val DISK_BYTES = 16 * ENTRY_BYTES
private val diskLock = Mutex()

private class FileDisplayStorage(private val root: File) : DisplayStorage {
    private val memory = LinkedHashMap<DisplayKey, ByteArray>(48, .75f, true)
    private var memoryBytes = 0

    private fun file(key: DisplayKey) = File(root,
        "${fileId(key.scope.account)}-${fileId(Json.encodeToString(key))}.json")

    private fun remember(key: DisplayKey, bytes: ByteArray) {
        memoryBytes += bytes.size - (memory.put(key, bytes)?.size ?: 0)
        while (memory.size > 48 || memoryBytes > MEMORY_BYTES) {
            memoryBytes -= memory.remove(memory.keys.first())!!.size
        }
    }

    override suspend fun <T : Any> read(key: DisplayKey, codec: KSerializer<T>, persistent: Boolean): T? =
        withContext(Dispatchers.IO) {
            diskLock.withLock {
                val cached = memory[key]
                try {
                    val bytes = cached ?: if (!persistent) return@withLock null else {
                        val file = file(key)
                        if (file.length() !in 1..ENTRY_BYTES.toLong()) return@withLock null
                        file.readBytes().also { file.setLastModified(System.currentTimeMillis()) }
                    }
                    Json.decodeFromString(codec, bytes.decodeToString()).also { if (cached == null) remember(key, bytes) }
                } catch (_: IOException) {
                    null
                } catch (_: IllegalArgumentException) {
                    if (persistent) file(key).delete()
                    null
                }
            }
        }

    override suspend fun <T : Any> write(
        key: DisplayKey, codec: KSerializer<T>, value: T, persistent: Boolean, valid: () -> Boolean,
    ) = withContext(Dispatchers.IO) {
        val bytes = Json.encodeToString(codec, value).encodeToByteArray()
        if (bytes.size > ENTRY_BYTES) return@withContext
        diskLock.withLock {
            if (!valid()) return@withLock
            remember(key, bytes)
            if (!persistent) return@withLock
            try {
                root.mkdirs()
                val target = file(key)
                val temp = File.createTempFile("${fileId(key.scope.account)}-", ".tmp", root)
                try {
                    temp.writeBytes(bytes)
                    if (!valid()) return@withLock
                    // Windows cannot rename over an existing target; Android can replace atomically.
                    if (!temp.renameTo(target) && target.delete()) temp.renameTo(target)
                } finally {
                    temp.delete()
                }
                var total = 0L
                val files = root.listFiles()?.map { it to it.lastModified() }.orEmpty()
                files.sortedByDescending { it.second }.forEachIndexed { index, (file, _) ->
                    total += file.length()
                    if (index >= 192 || total > DISK_BYTES || file.extension == "tmp") file.delete()
                }
            } catch (_: IOException) {
                // The result remains available to this session when storage is full or unavailable.
            }
        }
        Unit
    }

    override suspend fun clear(account: String?) = withContext(Dispatchers.IO) {
        diskLock.withLock {
            val prefix = account?.let { "${fileId(it)}-" }.orEmpty()
            memory.keys.removeAll { account == null || it.scope.account == account }
            memoryBytes = memory.values.sumOf { it.size }
            root.listFiles()?.forEach { if (it.name.startsWith(prefix)) it.delete() }
        }
        Unit
    }
}
