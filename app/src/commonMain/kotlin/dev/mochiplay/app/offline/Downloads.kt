package dev.mochiplay.app.offline

import dev.mochiplay.i18n.*

import org.jetbrains.compose.resources.StringResource
import dev.mochiplay.provider.Action
import dev.mochiplay.provider.AudioVariant
import dev.mochiplay.provider.Context
import dev.mochiplay.provider.MediaRef
import dev.mochiplay.provider.MusicProvider
import dev.mochiplay.provider.Network
import dev.mochiplay.provider.PlayTarget
import dev.mochiplay.provider.Reason
import dev.mochiplay.provider.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class DownloadStatus { WAITING, DOWNLOADING, PAUSED, COMPLETED, FAILED, EXPIRED }

/** During replacement [saved] remains playable until the new file and its index are committed. */
data class DownloadItem(
    val track: Track, val variant: AudioVariant, val status: DownloadStatus,
    val bytes: Long, val total: Long?, val message: String?, val saved: AudioVariant?,
    val pending: Boolean = status != DownloadStatus.COMPLETED
) {
    val progress: Float? get() = total?.takeIf { it > 0 }?.let { (bytes.toFloat() / it).coerceIn(0f, 1f) }
}

data class DownloadStorage(
    val directories: Map<String, String>, val directory: String,
    val budget: Long = 2L * 1024 * 1024 * 1024, val used: Long = 0,
    val available: Long? = null, val issue: StringResource? = null
) {
    val error: String? get() = issue?.let { text(it) }
}

internal data class SavedFile(
    val variant: AudioVariant, val directory: String, val name: String, val size: Long, val modified: Long
)

internal data class Entry(
    val track: Track, val variant: AudioVariant, val directory: String, val token: String,
    val status: DownloadStatus = DownloadStatus.WAITING,
    val bytes: Long = 0, val total: Long? = variant.bytes, val validator: String? = null,
    val error: DownloadFailure? = null, val saved: SavedFile? = null
) {
    val ref get() = track.ref
    val pending get() = status != DownloadStatus.COMPLETED
    val used get() = (saved?.size ?: 0L) + if (pending) bytes else 0L
    fun completed(file: SavedFile) = Entry(track, file.variant, file.directory, token,
        DownloadStatus.COMPLETED, file.size, file.size, saved = file)
}

internal data class Index(val directory: String, val budget: Long, val entries: List<Entry>)
internal data class DownloadFailure(val resource: StringResource, val code: Int? = null) {
    fun message() = if (code == null) text(resource) else text(resource, code)
}

internal class DownloadError(resource: StringResource, code: Int? = null) : Exception() {
    val failure = DownloadFailure(resource, code)
}

/** Only registered application directories and download-owned file names are writable. */
internal interface DownloadDisk {
    var allowed: Set<String>
    fun load(): Index?
    fun save(index: Index)
    fun clean(keep: Collection<Entry>)
    fun available(directory: String): Long?
    fun partialSize(entry: Entry): Long
    fun playable(saved: SavedFile): PlayTarget.File?
    fun deletePartial(entry: Entry)
    fun delete(saved: SavedFile)
    fun revoke()
    suspend fun transfer(
        source: String, entry: Entry, begin: (Long, Long?, String?) -> Long, progress: (Long) -> Unit
    ): String
    fun finish(entry: Entry, extension: String): SavedFile
}

internal expect fun openDisk(root: String, owner: String): DownloadDisk
internal expect fun downloadId(): String
internal expect val downloadDispatcher: CoroutineDispatcher
internal expect fun <T> locked(monitor: Any, action: () -> T): T

/** One queue per authorized provider/account/region. Only the byte pump runs outside the lock. */
class Downloads(val filesDir: String) {
    private val scope = CoroutineScope(SupervisorJob() + downloadDispatcher)
    private val writer = Mutex()
    private val rows = linkedMapOf<MediaRef, Entry>()
    private val _items = MutableStateFlow<List<DownloadItem>>(emptyList())
    private val _storage = MutableStateFlow(DownloadStorage(mapOf(filesDir to text(Res.string.offline_app_storage)), filesDir))
    val items: StateFlow<List<DownloadItem>> = _items.asStateFlow()
    val storage: StateFlow<DownloadStorage> = _storage.asStateFlow()

    private class Binding(val provider: MusicProvider, val disk: DownloadDisk) {
        private val state = provider.state.value
        fun current() = provider.state.value.let { it.account == state.account && it.region == state.region }
        fun accepts(ref: MediaRef) = ref.provider == provider.id &&
            (ref.account.isEmpty() || ref.account == state.account) &&
            (ref.region.isEmpty() || ref.region.equals(state.region, ignoreCase = true))
    }
    private class Transfer(val ref: MediaRef) { var job: Job? = null }
    private var bound: Binding? = null
    private var observer: Job? = null
    private var running: Transfer? = null
    private var network = Network.WIFI
    private var wifiOnly = true
    private var closed = false
    private val storageState get() = _storage.value

    private fun <T> sync(action: () -> T): T = locked(this, action)

    fun bind(provider: MusicProvider) = sync {
        detach()
        if (closed || provider.offline == null) return@sync
        val state = provider.state.value
        val owner = listOf(provider.id, state.account, state.region).joinToString("-") { it.encodeToByteArray().toHexString() }
        val disk = openDisk(filesDir, owner)
        disk.allowed = storageState.directories.keys
        val b = Binding(provider, disk)
        val index = try { disk.load() } catch (_: Exception) {
            _storage.value = storageState.copy(issue = Res.string.offline_index_read_error)
            return@sync
        }
        bound = b
        if (index != null) {
            _storage.value = storageState.copy(directory = index.directory, budget = index.budget)
            for (row in index.entries) if (b.accepts(row.ref)) rows[row.ref] = row
        }
        reconcile(b)
        observer = scope.launch {
            provider.state.collect {
                sync {
                    if (bound === b) {
                        if (b.current()) schedule(b) else detach()
                    }
                }
            }
        }
    }

    fun unbind() = sync { detach() }

    private fun detach() {
        observer?.cancel()
        observer = null
        stop()
        bound = null
        rows.clear()
        _items.value = emptyList()
        _storage.value = DownloadStorage(storageState.directories, filesDir)
    }

    fun close() = sync {
        closed = true
        detach()
        scope.cancel()
    }

    fun revoke() = sync {
        val disk = bound?.disk
        detach()
        disk?.revoke()
        Unit
    }

    fun setNetwork(network: Network, wifiOnly: Boolean) = sync {
        this.network = network
        this.wifiOnly = wifiOnly
        bound?.let { schedule(it) }
        Unit
    }

    /** The launcher supplies only application-accessible roots. Existing files never silently move. */
    fun setDirectories(directories: Map<String, String>) = sync {
        val options = directories.filterValues { it.isNotBlank() && it != filesDir }
        _storage.value = storageState.copy(directories = mapOf(filesDir to text(Res.string.offline_app_storage)) + options.entries.associate { it.value to it.key })
        val b = bound ?: return@sync
        b.disk.allowed = storageState.directories.keys
        reconcile(b)
    }

    fun setDirectory(directory: String) = sync {
        val b = bound ?: return@sync
        if (directory !in b.disk.allowed) return@sync
        _storage.value = storageState.copy(directory = directory)
        persist(b)
        publish(b)
    }

    fun setBudget(bytes: Long) = sync {
        val b = bound ?: return@sync
        if (bytes <= 0 || bytes == storageState.budget) return@sync
        stop()
        _storage.value = storageState.copy(budget = bytes)
        persist(b)
        schedule(b)
    }

    private fun reconcile(b: Binding) {
        b.disk.clean(rows.values)
        for (row in rows.values.toList()) {
            val saved = row.saved
            val valid = if (saved != null && saved.directory in b.disk.allowed && b.disk.playable(saved) == null) {
                damaged(b, row)
            } else row
            if (valid.pending && valid.directory in b.disk.allowed) {
                rows[row.ref] = valid.copy(bytes = b.disk.partialSize(valid))
            }
        }
        schedule(b)
    }

    private fun damaged(b: Binding, row: Entry): Entry {
        row.saved?.let { b.disk.delete(it) }
        val next = if (row.pending) row.copy(saved = null) else Entry(row.track, row.variant,
            row.directory, downloadId(), DownloadStatus.FAILED, error = DownloadFailure(Res.string.offline_file_damaged))
        rows[row.ref] = next
        return next
    }

    fun file(track: Track): Pair<PlayTarget.File, AudioVariant>? = sync {
        val b = bound ?: return@sync null
        val row = rows[track.ref] ?: return@sync null
        val saved = row.saved ?: return@sync null
        if (!b.current() || saved.directory !in b.disk.allowed ||
            !b.provider.availability(Action.OFFLINE_PLAY, Context(track, network)).enabled) return@sync null
        val file = b.disk.playable(saved)
        if (file == null) {
            damaged(b, row)
            persist(b)
            publish(b)
            return@sync null
        }
        file to saved.variant
    }

    fun enqueue(track: Track, variant: AudioVariant) = sync {
        val b = bound ?: return@sync
        if (!b.current() || !b.accepts(track.ref)) return@sync
        val access = b.provider.availability(Action.DOWNLOAD, Context(track, network))
        if (!access.enabled && access.reason != Reason.OFFLINE) return@sync
        val offered = track.variants.firstOrNull { it.id == variant.id && it.offline } ?: return@sync
        val old = rows[track.ref]
        if (old?.variant?.id == offered.id && old.pending && old.directory == storageState.directory) {
            if (old.status != DownloadStatus.DOWNLOADING) resume(track)
            return@sync
        }
        if (old != null) {
            stop(track.ref)
            if (old.pending) b.disk.deletePartial(old)
        }
        rows[track.ref] = Entry(track, offered, storageState.directory, downloadId(), saved = old?.saved)
        persist(b)
        schedule(b)
    }

    fun pause(track: Track) = change(track.ref, DownloadStatus.PAUSED)
    fun pauseAll() = change(null, DownloadStatus.PAUSED)
    fun resume(track: Track) = change(track.ref, DownloadStatus.WAITING)
    fun resumeAll() = change(null, DownloadStatus.WAITING)
    fun cancel(track: Track) = change(track.ref, null)
    fun cancelAll() = change(null, null)
    fun remove(track: Track) = change(track.ref, null, removeSaved = true)
    fun removeAll() = change(null, null, removeSaved = true)

    private fun change(ref: MediaRef?, status: DownloadStatus?, removeSaved: Boolean = false) = sync {
        val b = bound ?: return@sync
        for (row in rows.values.toList()) {
            if (ref != null && row.ref != ref || !removeSaved && !row.pending) continue
            if (status == DownloadStatus.PAUSED && row.status == DownloadStatus.FAILED) continue
            if (status == DownloadStatus.WAITING && row.status == DownloadStatus.DOWNLOADING) continue
            stop(row.ref)
            if (status != null) {
                rows[row.ref] = rows.getValue(row.ref).copy(status = status, error = null)
            } else {
                b.disk.deletePartial(row)
                if (!removeSaved && row.saved != null) rows[row.ref] = row.completed(row.saved)
                else {
                    rows.remove(row.ref)
                    row.saved?.let { b.disk.delete(it) }
                }
            }
        }
        persist(b)
        schedule(b)
    }

    private fun stop(ref: MediaRef? = null) {
        val work = running ?: return
        if (ref != null && ref != work.ref) return
        running = null
        work.job?.cancel()
        rows[work.ref]?.let {
            rows[work.ref] = it.copy(status = DownloadStatus.WAITING, bytes = bound?.disk?.partialSize(it) ?: it.bytes)
        }
    }

    private fun blocked(b: Binding, row: Entry): Pair<DownloadStatus, String>? {
        if (row.directory !in b.disk.allowed) return DownloadStatus.WAITING to text(Res.string.offline_location_unavailable)
        val action = if (row.pending) Action.DOWNLOAD else Action.OFFLINE_PLAY
        val access = b.provider.availability(action, Context(row.track, network))
        if (!access.enabled && (access.reason != Reason.OFFLINE || !row.pending)) {
            return DownloadStatus.EXPIRED to access.message.ifBlank { text(Res.string.offline_access_expired) }
        }
        if (row.pending && row.status != DownloadStatus.PAUSED && row.status != DownloadStatus.FAILED) {
            if (network == Network.OFFLINE || !access.enabled) return DownloadStatus.WAITING to text(Res.string.offline_waiting_network)
            if (wifiOnly && network != Network.WIFI) return DownloadStatus.WAITING to text(Res.string.offline_waiting_wifi)
        }
        return null
    }

    private fun schedule(b: Binding) {
        if (!b.current()) return detach()
        running?.let { if (blocked(b, rows.getValue(it.ref)) != null) stop() }
        if (running == null && storageState.issue == null) {
            val row = rows.values.firstOrNull { it.status == DownloadStatus.WAITING && blocked(b, it) == null }
            if (row != null) {
                val work = Transfer(row.ref)
                running = work
                rows[row.ref] = row.copy(status = DownloadStatus.DOWNLOADING)
                work.job = scope.launch { writer.withLock { transfer(b, work, row) } }
            }
        }
        publish(b)
    }

    private fun publish(b: Binding, progressOnly: Boolean = false) {
        val used = rows.values.sumOf { it.used }
        val space = if (progressOnly) storageState.available else b.disk.available(storageState.directory)
        _storage.value = storageState.copy(used = used, available = space)
        _items.value = rows.values.map { row ->
            val why = blocked(b, row)
            DownloadItem(row.track, row.variant, why?.first ?: row.status, row.bytes, row.total,
                why?.second ?: row.error?.message(), row.saved?.variant, row.pending)
        }
    }

    private fun persist(b: Binding): Boolean = try {
        b.disk.save(Index(storageState.directory, storageState.budget, rows.values.toList()))
        _storage.value = storageState.copy(issue = null)
        true
    } catch (_: Exception) {
        _storage.value = storageState.copy(issue = Res.string.offline_index_write_error)
        false
    }

    private suspend fun transfer(b: Binding, work: Transfer, row: Entry) {
        fun current(): Entry {
            if (running !== work || !b.current()) throw CancellationException()
            return rows.getValue(row.ref)
        }
        try {
            val offline = b.provider.offline ?: throw DownloadError(Res.string.offline_unsupported)
            val source = offline.source(row.track, row.variant)
            val extension = b.disk.transfer(source, row, begin = { offset, total, validator ->
                sync {
                    val next = current().copy(bytes = offset, total = total, validator = validator)
                    rows[row.ref] = next
                    val remaining = storageState.budget - rows.values.sumOf { it.used } + offset
                    if (remaining < (total ?: offset)) throw DownloadError(Res.string.offline_over_budget)
                    if (!persist(b)) throw DownloadError(Res.string.offline_save_failed)
                    publish(b)
                    remaining
                }
            }, progress = { bytes ->
                sync {
                    rows[row.ref] = current().copy(bytes = bytes)
                    publish(b, progressOnly = true)
                }
            })
            sync {
                val next = current()
                if (blocked(b, next) != null) {
                    stop()
                    schedule(b)
                    return@sync
                }
                val file = b.disk.finish(next, extension)
                rows[row.ref] = next.completed(file)
                if (!persist(b)) {
                    b.disk.delete(file)
                    rows[row.ref] = next.copy(status = DownloadStatus.FAILED, bytes = 0, error = DownloadFailure(Res.string.offline_save_failed))
                } else next.saved?.let { b.disk.delete(it) }
                running = null
                schedule(b)
            }
        } catch (e: Exception) {
            sync {
                if (running !== work) return@sync
                running = null
                val message = if (e is DownloadError) e.failure else DownloadFailure(Res.string.offline_retry_network)
                rows[row.ref] = rows.getValue(row.ref).copy(status = DownloadStatus.FAILED,
                    bytes = b.disk.partialSize(row), error = message)
                persist(b)
                schedule(b)
            }
        }
    }
}
