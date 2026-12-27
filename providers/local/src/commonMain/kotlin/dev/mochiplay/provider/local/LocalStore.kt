package dev.mochiplay.provider.local

import dev.mochiplay.i18n.*
import dev.mochiplay.provider.ImportedFile
import dev.mochiplay.provider.Library
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal data class Snapshot(
    val files: Map<String, ImportedFile> = emptyMap(),
    val library: Library = Library()
)

/** The library points at one of two index files. A single atomic rename commits both on import;
 * ordinary history and playlist writes never have to copy all the lyrics. */
internal class LocalStore(filesDir: String) {
    @Serializable
    private data class Manifest(val library: Library, val alternate: Boolean)

    private val root = LocalFile(filesDir).let { LocalFile(it, "local") }
    private val manifest = LocalFile(root, "library.json")
    private val pending = LocalFile(root, "library.tmp")
    private fun index(alternate: Boolean) = LocalFile(root, if (alternate) "index-b.json" else "index-a.json")
    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Mutex()
    private var alternate = false
    var cached: Snapshot? = null
        private set

    // Opening the provider to display its terms must not read any files.
    private fun load(): Snapshot {
        cached?.let { return it }
        if (!manifest.exists) return Snapshot()
        try {
            val saved = json.decodeFromString<Manifest>(manifest.readText())
            val files = json.decodeFromString<Map<String, ImportedFile>>(index(saved.alternate).readText())
            alternate = saved.alternate
            return Snapshot(files, saved.library).also { cached = it }
        } catch (e: Exception) {
            throw IllegalStateException(text(Res.string.local_read_failed), e)
        }
    }

    suspend fun read(): Snapshot = withContext(Dispatchers.Default) { lock.withLock { load() } }

    private inline fun <reified T> write(file: LocalFile, value: T) {
        file.writeText(json.encodeToString(value))
    }

    suspend fun update(change: (Snapshot) -> Snapshot): Snapshot = withContext(Dispatchers.Default) {
        lock.withLock {
            val old = load()
            val next = change(old)
            if (old == next) return@withLock old
            try {
                root.createDirectories()
            } catch (e: Exception) {
                throw IllegalStateException(text(Res.string.local_folder_failed), e)
            }
            val reindex = cached == null || old.files != next.files
            val slot = if (reindex) !alternate else alternate
            try {
                if (reindex) write(index(slot), next.files)
                write(pending, Manifest(next.library, slot))
                pending.atomicReplace(manifest)
            } catch (e: Exception) {
                pending.delete()
                if (reindex) index(slot).delete()
                throw IllegalStateException(text(Res.string.local_write_failed), e)
            }
            cached = next
            alternate = slot
            if (reindex) index(!slot).delete()
            next
        }
    }

    suspend fun clear() = withContext(Dispatchers.Default) {
        lock.withLock {
            cached = null
            // Only remove files owned by this provider, never paths from imported tags or playlists.
            val covers = LocalFile(root, "covers")
            val owned = listOf(manifest, pending, index(false), index(true)) + covers.listFiles()
            val failed = owned.filter { it.exists && !it.delete() }
            check(failed.isEmpty()) { text(Res.string.local_clear_failed) }
        }
    }
}
