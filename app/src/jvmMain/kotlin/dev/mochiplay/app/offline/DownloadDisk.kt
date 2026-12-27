package dev.mochiplay.app.offline

import dev.mochiplay.i18n.*

import dev.mochiplay.provider.AudioVariant
import dev.mochiplay.provider.PlayTarget
import dev.mochiplay.provider.Track
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.util.UUID

internal actual val downloadDispatcher: CoroutineDispatcher = Dispatchers.IO
internal actual fun <T> locked(monitor: Any, action: () -> T): T = synchronized(monitor, action)
internal actual fun downloadId(): String = UUID.randomUUID().toString()
internal actual fun openDisk(root: String, owner: String): DownloadDisk = FileDisk(root, owner)

private val json = Json { ignoreUnknownKeys = true }
private val tokenPattern = Regex("[0-9a-f-]{36}")
private val mediaPattern = Regex("[0-9a-f-]{36}\\.[a-z0-9]{1,8}")
private val rangePattern = Regex("bytes (\\d+)-(\\d+)/(\\d+)", RegexOption.IGNORE_CASE)
private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content
private fun JsonObject.number(key: String) = getValue(key).jsonPrimitive.long
private fun JsonObject.variant() = json.decodeFromJsonElement(AudioVariant.serializer(), getValue("variant"))

// An index contains stable metadata and random, download-owned names, never a signed media URL.
private fun Entry.encode() = buildJsonObject {
    put("track", json.encodeToJsonElement(Track.serializer(), track))
    put("variant", json.encodeToJsonElement(AudioVariant.serializer(), variant))
    put("directory", directory)
    put("token", token)
    put("status", status.name)
    total?.let { put("total", it) }
    validator?.let { put("validator", it) }
    saved?.let { file ->
        put("saved", buildJsonObject {
            put("variant", json.encodeToJsonElement(AudioVariant.serializer(), file.variant))
            put("directory", file.directory)
            put("name", file.name)
            put("size", file.size)
            put("modified", file.modified)
        })
    }
}

private fun JsonObject.entry(): Entry {
    val saved = get("saved")?.jsonObject?.let {
        require(mediaPattern.matches(it.text("name")))
        SavedFile(it.variant(), it.text("directory"), it.text("name"), it.number("size"), it.number("modified"))
    }
    val token = text("token")
    require(tokenPattern.matches(token))
    val status = when (val s = DownloadStatus.valueOf(text("status"))) {
        DownloadStatus.DOWNLOADING, DownloadStatus.EXPIRED -> DownloadStatus.WAITING
        else -> s
    }
    val bytes = if (status == DownloadStatus.COMPLETED) requireNotNull(saved).size else 0L
    return Entry(json.decodeFromJsonElement(Track.serializer(), getValue("track")), variant(), text("directory"),
        token, status, bytes, get("total")?.jsonPrimitive?.long, get("validator")?.jsonPrimitive?.content,
        if (status == DownloadStatus.FAILED) DownloadFailure(Res.string.offline_incomplete) else null, saved)
}

private class FileDisk(root: String, owner: String) : DownloadDisk {
    private val folder = "mochiplay-offline/$owner"
    private val metadata = File(root, folder)
    private val index = File(metadata, "index.json")
    private val backup = File(metadata, "index.bak")
    private val temp = File(metadata, "index.new")
    @Volatile override var allowed = emptySet<String>()

    private fun file(directory: String, name: String): File {
        if (directory !in allowed) throw DownloadError(Res.string.offline_location_unavailable)
        return File(File(directory, folder), name)
    }
    private fun partial(row: Entry) = file(row.directory, "${row.token}.part")
    private fun media(saved: SavedFile) = file(saved.directory, saved.name)

    override fun load(): Index? {
        val from = when {
            index.isFile -> index
            backup.isFile -> backup
            else -> return null
        }
        val obj = json.parseToJsonElement(from.readText()).jsonObject
        return Index(obj.text("directory"), obj.number("budget"), obj.getValue("entries").jsonArray.map { it.jsonObject.entry() })
    }

    override fun save(index: Index) {
        val encoded = buildJsonObject {
            put("directory", index.directory)
            put("budget", index.budget)
            put("entries", buildJsonArray { index.entries.forEach { add(it.encode()) } })
        }
        metadata.mkdirs()
        temp.writeText(encoded.toString())
        if (this.index.exists()) {
            backup.delete()
            check(this.index.renameTo(backup))
        }
        if (!temp.renameTo(this.index)) {
            backup.renameTo(this.index)
            throw DownloadError(Res.string.offline_save_failed)
        }
        backup.delete()
    }

    override fun clean(keep: Collection<Entry>) {
        val names = buildSet {
            for (row in keep) {
                if (row.pending) add("${row.token}.part")
                row.saved?.let { add(it.name) }
            }
        }
        for (root in allowed) {
            File(root, folder).listFiles()?.forEach {
                if (it.name !in names && mediaPattern.matches(it.name)) it.delete()
            }
        }
    }

    override fun available(directory: String): Long? {
        if (directory !in allowed) return null
        var root = File(directory)
        while (!root.exists()) root = root.parentFile ?: return null
        return root.usableSpace.takeIf { it > 0 }
    }
    override fun partialSize(entry: Entry) = if (entry.directory in allowed) partial(entry).length() else 0L
    override fun playable(saved: SavedFile): PlayTarget.File? {
        val file = media(saved)
        if (!file.isFile || saved.size <= 0 || file.length() != saved.size || file.lastModified() != saved.modified) return null
        return PlayTarget.File(file.toURI().toASCIIString())
    }
    override fun deletePartial(entry: Entry) { if (entry.directory in allowed) partial(entry).delete() }
    override fun delete(saved: SavedFile) { if (saved.directory in allowed) media(saved).delete() }
    override fun revoke() {
        clean(emptyList())
        index.delete()
        backup.delete()
        temp.delete()
        for (root in allowed) File(root, folder).delete()
    }

    override suspend fun transfer(
        source: String, entry: Entry, begin: (Long, Long?, String?) -> Long, progress: (Long) -> Unit
    ): String {
        currentCoroutineContext().ensureActive()
        val uri = URI(source)
        val part = partial(entry)
        val offset = part.length()
        when (uri.scheme?.lowercase()) {
            "file" -> {
                val original = File(uri)
                val size = original.length()
                val validator = "file:$size:${original.lastModified()}"
                val start = if (validator == entry.validator && offset <= size) offset else 0L
                FileInputStream(original).use { input ->
                    input.channel.position(start)
                    copy(input, part, start, size, validator, begin, progress, local = true)
                }
            }
            "http", "https" -> http(uri, entry, part, offset, begin, progress)
            else -> throw DownloadError(Res.string.offline_bad_source)
        }
        return uri.path?.substringAfterLast('.', "")?.lowercase()?.takeIf {
            it in setOf("m4a", "mp4", "mp3", "flac", "aac", "wav", "opus", "ogg", "webm", "mkv", "alac")
        } ?: "media"
    }

    private suspend fun http(
        uri: URI, row: Entry, part: File, offset: Long, begin: (Long, Long?, String?) -> Long, progress: (Long) -> Unit
    ) {
        var start = offset.takeIf { row.total == null || it < row.total } ?: 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val conn = uri.toURL().openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = 12_000
                conn.readTimeout = 12_000
                conn.setRequestProperty("Accept-Encoding", "identity")
                if (start > 0) {
                    conn.setRequestProperty("Range", "bytes=$start-")
                    row.validator?.let { conn.setRequestProperty("If-Range", it) }
                }
                val code = conn.responseCode
                val validator = conn.getHeaderField("ETag")?.takeUnless { it.startsWith("W/") }
                    ?: conn.getHeaderField("Last-Modified")
                val total: Long?
                when (code) {
                    200 -> {
                        start = 0 // Server ignored Range, or If-Range no longer matched.
                        total = conn.getHeaderField("Content-Length")?.toLongOrNull() ?: row.variant.bytes
                    }
                    206 -> {
                        val range = rangePattern.matchEntire(conn.getHeaderField("Content-Range").orEmpty())?.groupValues
                        total = range?.get(3)?.toLongOrNull()
                        if (total == null || range[1].toLongOrNull() != start || range[2].toLongOrNull() != total - 1 ||
                            start > 0 && ((row.total != null && row.total != total) ||
                                (row.validator != null && validator != null && row.validator != validator))) {
                            if (start == 0L) throw DownloadError(Res.string.offline_invalid_range)
                            start = 0
                            continue
                        }
                    }
                    416 -> {
                        if (start == 0L) throw DownloadError(Res.string.offline_version_changed)
                        start = 0
                        continue
                    }
                    401, 403 -> throw DownloadError(Res.string.offline_sign_in_again)
                    else -> throw DownloadError(Res.string.offline_request_failed, code)
                }
                conn.inputStream.use { copy(it, part, start, total, validator, begin, progress, local = false) }
                return
            } finally {
                conn.disconnect()
            }
        }
    }

    private suspend fun copy(
        input: InputStream, part: File, offset: Long, total: Long?, validator: String?,
        begin: (Long, Long?, String?) -> Long, progress: (Long) -> Unit, local: Boolean
    ) {
        val budget = begin(offset, total, validator)
        val parent = requireNotNull(part.parentFile)
        parent.mkdirs()
        val free = parent.usableSpace
        if (total != null && free > 0 && total - offset > free) throw DownloadError(Res.string.offline_not_enough_space)
        // Bound local transfers too, with finer chunks for short clips. Progress is actual bytes written.
        val chunk = if (local && total != null) (total / 32).coerceIn(4096, 128 * 1024).toInt() else 64 * 1024
        val buffer = ByteArray(chunk)
        var bytes = offset
        var lastUpdate = 0L
        currentCoroutineContext().ensureActive()
        FileOutputStream(part, offset > 0).use { out ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = input.read(buffer)
                if (n == -1) break
                currentCoroutineContext().ensureActive()
                if (bytes + n > budget) throw DownloadError(Res.string.offline_over_budget)
                if (total != null && bytes + n > total) throw DownloadError(Res.string.offline_wrong_size)
                out.write(buffer, 0, n)
                bytes += n
                val now = System.nanoTime()
                if (now - lastUpdate >= 80_000_000) {
                    progress(bytes)
                    lastUpdate = now
                }
                if (local && bytes < (total ?: Long.MAX_VALUE)) delay(55)
            }
            if (bytes <= 0 || total != null && total != bytes) throw DownloadError(Res.string.offline_incomplete_file)
            out.fd.sync()
        }
        progress(bytes)
    }

    override fun finish(entry: Entry, extension: String): SavedFile {
        val part = partial(entry)
        val file = file(entry.directory, "${entry.token}.$extension")
        if (part.length() != entry.bytes || !part.renameTo(file)) throw DownloadError(Res.string.offline_write_failed)
        return SavedFile(entry.variant, entry.directory, file.name, file.length(), file.lastModified())
    }
}
