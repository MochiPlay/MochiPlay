package dev.mochiplay.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import okio.ByteString.Companion.encodeUtf8
import okio.ByteString.Companion.toByteString

internal fun openDisplayStorage(filesDir: String, provider: String): DisplayStorage =
    FileDisplayStorage("$filesDir/display-cache/${fileId(provider)}".toPath())

// UUID.nameUUIDFromBytes-compatible ID keeps existing cache filenames stable.
private fun fileId(value: String): String {
    val bytes = value.encodeUtf8().md5().toByteArray()
    bytes[6] = ((bytes[6].toInt() and 0x0f) or 0x30).toByte()
    bytes[8] = ((bytes[8].toInt() and 0x3f) or 0x80).toByte()
    val hex = bytes.toByteString().hex()
    return "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-${hex.substring(16, 20)}-${hex.substring(20)}"
}

private const val ENTRY_BYTES = 1024 * 1024
private const val MEMORY_BYTES = 4 * ENTRY_BYTES
private const val DISK_BYTES = 16 * ENTRY_BYTES
private val diskLock = Mutex()
private val fs = FileSystem.SYSTEM

private class FileDisplayStorage(private val root: Path) : DisplayStorage {
    private val memory = LinkedHashMap<DisplayKey, ByteArray>(48)
    private var memoryBytes = 0

    private fun file(key: DisplayKey) = root /
        "${fileId(key.scope.account)}-${fileId(Json.encodeToString(key))}.json"

    private fun remember(key: DisplayKey, bytes: ByteArray) {
        memoryBytes += bytes.size - (memory.put(key, bytes)?.size ?: 0)
        while (memory.size > 48 || memoryBytes > MEMORY_BYTES) {
            memoryBytes -= memory.remove(memory.keys.first())!!.size
        }
    }

    override suspend fun <T : Any> read(key: DisplayKey, codec: KSerializer<T>, persistent: Boolean): T? =
        withContext(Dispatchers.Default) {
            diskLock.withLock {
                val cached = memory.remove(key)?.also { memory[key] = it }
                try {
                    val bytes = cached ?: if (!persistent) return@withLock null else {
                        val path = file(key)
                        val metadata = fs.metadataOrNull(path) ?: return@withLock null
                        if (!metadata.isRegularFile || metadata.size !in 1..ENTRY_BYTES.toLong()) return@withLock null
                        fs.read(path) { readByteArray() }
                    }
                    Json.decodeFromString(codec, bytes.decodeToString()).also { if (cached == null) remember(key, bytes) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (persistent && cached == null) fs.delete(file(key), mustExist = false)
                    null
                }
            }
        }

    override suspend fun <T : Any> write(
        key: DisplayKey, codec: KSerializer<T>, value: T, persistent: Boolean, valid: () -> Boolean,
    ) = withContext(Dispatchers.Default) {
        val bytes = Json.encodeToString(codec, value).encodeToByteArray()
        if (bytes.size > ENTRY_BYTES) return@withContext
        diskLock.withLock {
            if (!valid()) return@withLock
            remember(key, bytes)
            if (!persistent) return@withLock
            runCatching {
                fs.createDirectories(root)
                val target = file(key)
                val temp = root / "${target.name}.tmp"
                try {
                    fs.write(temp) { write(bytes) }
                    if (!valid()) return@withLock
                    runCatching { fs.atomicMove(temp, target) }.getOrElse {
                        fs.delete(target, mustExist = false)
                        fs.atomicMove(temp, target)
                    }
                } finally {
                    fs.delete(temp, mustExist = false)
                }
                var total = 0L
                fs.list(root).mapNotNull { path -> fs.metadataOrNull(path)?.let { path to it } }
                    .sortedByDescending { it.second.lastModifiedAtMillis ?: 0L }
                    .forEachIndexed { index, (path, metadata) ->
                        total += metadata.size ?: 0L
                        if (index >= 192 || total > DISK_BYTES || path.name.endsWith(".tmp")) fs.delete(path, mustExist = false)
                    }
            }
        }
        Unit
    }

    override suspend fun clear(account: String?) = withContext(Dispatchers.Default) {
        diskLock.withLock {
            val prefix = account?.let { "${fileId(it)}-" }.orEmpty()
            memory.keys.removeAll { account == null || it.scope.account == account }
            memoryBytes = memory.values.sumOf { it.size }
            if (fs.exists(root)) fs.list(root).forEach { if (it.name.startsWith(prefix)) fs.delete(it, mustExist = false) }
        }
        Unit
    }
}
