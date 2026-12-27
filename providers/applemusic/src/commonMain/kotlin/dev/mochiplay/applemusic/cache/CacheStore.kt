package dev.mochiplay.applemusic.cache

import kotlin.jvm.JvmInline
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

@JvmInline
value class CacheKind(val value: String) {
    companion object {
        val PLAYBACK = CacheKind("playback")
        val MANIFESTS = CacheKind("manifests")
        val KEYS = CacheKind("keys")
        val COVERS = CacheKind("covers")
        val UPLOADS = CacheKind("uploads")
        val AUDIO = CacheKind("audio")
        internal val known = setOf(PLAYBACK, MANIFESTS, KEYS, COVERS, UPLOADS, AUDIO)
    }
}

data class Usage(val entries: Int = 0, val files: Int = 0, val bytes: Long = 0) {
    operator fun plus(other: Usage) = Usage(entries + other.entries, files + other.files, bytes + other.bytes)
}

typealias Report = Map<CacheKind, Usage>
fun Report.total() = values.fold(Usage(), Usage::plus)
fun validate(kinds: Collection<CacheKind>) = kinds.forEach { require(it in CacheKind.known) { "Unknown cache class: ${it.value}" } }
fun includes(kinds: Collection<CacheKind>, kind: CacheKind) = kinds.isEmpty() || kind in kinds

interface CacheStore {
    suspend fun cacheStats(): Report
    suspend fun clearCache(kinds: Collection<CacheKind> = emptyList())
}

class CacheException(val partial: Report, failures: List<Exception>) : RuntimeException("Cache operation failed", failures.first()) {
    init { failures.drop(1).forEach { addSuppressed(it) } }
}

class CacheGroup(private vararg val stores: CacheStore) : CacheStore {
    override suspend fun cacheStats(): Report = collect { it.cacheStats() }

    override suspend fun clearCache(kinds: Collection<CacheKind>) {
        val selection = kinds.toSet()
        validate(selection)
        collect { it.clearCache(selection); emptyMap() }
    }

    private suspend fun collect(action: suspend (CacheStore) -> Report): Report {
        val report = mutableMapOf<CacheKind, Usage>()
        val failures = mutableListOf<Exception>()
        for (store in stores) {
            currentCoroutineContext().ensureActive()
            val result = try {
                action(store)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failures.add(e)
                (e as? CacheException)?.partial.orEmpty()
            }
            for ((kind, usage) in result) report[kind] = (report[kind] ?: Usage()) + usage
        }
        if (failures.isNotEmpty()) throw CacheException(report, failures)
        return report
    }
}
