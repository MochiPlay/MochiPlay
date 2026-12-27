package dev.mochiplay.provider.applemusic

import dev.mochiplay.applemusic.internal.crypto.AmEncoding
import dev.mochiplay.provider.BrowseSnapshot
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
import java.io.IOException

/** One replaceable view per account. Only browse metadata is serializable here. */
@OptIn(ExperimentalSerializationApi::class)
internal class BrowseCache(private val root: File, private val now: () -> Long = System::currentTimeMillis) {
    @Serializable
    data class Key(val account: String, val storefront: String, val language: String, val version: String)

    @Serializable
    data class Entry(val key: Key, val fetchedAt: Long, val snapshot: BrowseSnapshot)

    private val lock = Mutex()
    private var memory: Entry? = null
    private fun file(account: String) = File(root, AmEncoding.toHex(account.encodeToByteArray()) + ".json")

    suspend fun read(key: Key): Entry? = withContext(Dispatchers.IO) {
        lock.withLock {
            val entry = memory?.takeIf { it.key == key } ?: run {
                val target = file(key.account)
                if (!target.isFile) File(root, target.name + ".bak").renameTo(target)
                if (!target.isFile) return@withLock null
                try {
                    if (target.length() !in 1..MAX_BYTES) throw IOException("Invalid browse cache size")
                    target.inputStream().buffered().use { Json.decodeFromStream<Entry>(it) }
                } catch (_: IOException) {
                    return@withLock null
                } catch (_: IllegalArgumentException) {
                    target.delete()
                    return@withLock null
                }
            }
            if (entry.key != key || entry.snapshot.partial) return@withLock null
            memory = entry
            entry
        }
    }

    suspend fun save(key: Key, snapshot: BrowseSnapshot) = store { Entry(key, now(), snapshot) }

    // A local edit must not extend the freshness of the remote catalog.
    suspend fun edit(account: String, library: Library) = store {
        val entry = memory?.takeIf { it.key.account == account } ?: return@store null
        entry.copy(snapshot = entry.snapshot.copy(library = library))
    }

    private suspend fun store(next: () -> Entry?) = withContext(Dispatchers.IO) {
        lock.withLock {
            val entry = next() ?: return@withLock
            memory = entry
            val target = file(entry.key.account)
            try {
                root.mkdirs()
                val temp = File.createTempFile("browse-", ".tmp", root)
                try {
                    temp.outputStream().buffered().use { Json.encodeToStream(entry, it) }
                    if (temp.length() <= MAX_BYTES && !temp.renameTo(target)) {
                        // On Windows renameTo cannot replace an existing file. Keep the old file until promotion.
                        val backup = File(root, target.name + ".bak")
                        if (target.renameTo(backup)) {
                            if (temp.renameTo(target)) backup.delete() else backup.renameTo(target)
                        }
                    }
                } finally {
                    temp.delete()
                }
            } catch (_: IOException) {
                // Disk pressure must not turn a successful sync into a failed library operation.
                Unit
            }
        }
    }

    suspend fun clear(account: String? = null) = withContext(Dispatchers.IO) {
        lock.withLock {
            if (account == null || memory?.key?.account == account) memory = null
            if (account == null) root.deleteRecursively() else {
                val target = file(account)
                target.delete()
                File(root, target.name + ".bak").delete()
            }
        }
    }

    private companion object { const val MAX_BYTES = 32L * 1024 * 1024 }
}
