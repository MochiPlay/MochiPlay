package dev.mochiplay.provider.local

import dev.mochiplay.i18n.*
import dev.mochiplay.provider.ImportedFile
import dev.mochiplay.provider.Library
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.io.File

internal data class Snapshot(
    val files: Map<String, ImportedFile> = emptyMap(),
    val library: Library = Library()
)

/** The library points at one of two index files. A single rename commits both on import;
 *  ordinary history and playlist writes never have to copy all the lyrics. */
@OptIn(ExperimentalSerializationApi::class)
internal class LocalStore(filesDir: String) {
    @Serializable
    private data class Manifest(val library: Library, val alternate: Boolean)

    private val root = File(filesDir, "local")
    private val manifest = File(root, "library.json")
    private val pending = File(root, "library.tmp")
    private fun index(alternate: Boolean) = File(root, if (alternate) "index-b.json" else "index-a.json")
    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Mutex()
    private var alternate = false
    @Volatile
    var cached: Snapshot? = null
        private set

    // Opening the provider to display its terms must not read any files.
    private fun load(): Snapshot {
        cached?.let { return it }
        if (!manifest.exists()) return Snapshot()
        try {
            val saved = manifest.inputStream().use { json.decodeFromStream<Manifest>(it) }
            val files = index(saved.alternate).inputStream().use {
                json.decodeFromStream<Map<String, ImportedFile>>(it)
            }
            alternate = saved.alternate
            return Snapshot(files, saved.library).also { cached = it }
        } catch (e: Exception) {
            throw IllegalStateException(text(Res.string.local_read_failed), e)
        }
    }

    suspend fun read(): Snapshot = withContext(Dispatchers.IO) { lock.withLock { load() } }

    private inline fun <reified T> write(file: File, value: T) {
        file.outputStream().use { stream ->
            json.encodeToStream(value, stream)
            stream.fd.sync()
        }
    }

    suspend fun update(change: (Snapshot) -> Snapshot): Snapshot = withContext(Dispatchers.IO) {
        lock.withLock {
            val old = load()
            val next = change(old)
            if (old == next) return@withLock old
            check(root.isDirectory || root.mkdirs()) { text(Res.string.local_folder_failed) }
            val reindex = cached == null || old.files != next.files
            val slot = if (reindex) !alternate else alternate
            try {
                if (reindex) write(index(slot), next.files)
                write(pending, Manifest(next.library, slot))
                pending.replace(manifest)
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

    suspend fun clear() = withContext(Dispatchers.IO) {
        lock.withLock {
            cached = null
            // Only remove files owned by this provider, never paths from imported tags or playlists.
            val covers = File(root, "covers")
            val owned = listOf(manifest, pending, index(false), index(true)) + covers.listFiles().orEmpty()
            val failed = owned.filter { it.exists() && !it.delete() }
            check(failed.isEmpty()) { text(Res.string.local_clear_failed) }
        }
    }
}
