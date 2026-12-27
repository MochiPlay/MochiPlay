package dev.mochiplay.app.offline

import dev.mochiplay.i18n.*
import dev.mochiplay.provider.AudioVariant
import dev.mochiplay.provider.PlayTarget
import dev.mochiplay.provider.Track
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.prepareGet
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.Url
import io.ktor.http.decodeURLPart
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.*
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import okio.BufferedSource
import okio.buffer
import okio.use

internal fun openDisk(root: String, owner: String): DownloadDisk = FileDisk(root, owner)
internal expect fun newDownloadId(): String
internal expect fun usableSpace(path: String): Long?
internal fun downloadId(): String = newDownloadId()

private val json = Json { ignoreUnknownKeys = true }
private val tokenPattern = Regex("[0-9a-f-]{36}")
private val mediaPattern = Regex("[0-9a-f-]{36}\\.[a-z0-9]{1,8}")
private val rangePattern = Regex("bytes (\\d+)-(\\d+)/(\\d+)", RegexOption.IGNORE_CASE)
private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content
private fun JsonObject.number(key: String) = getValue(key).jsonPrimitive.long
private fun JsonObject.variant() = json.decodeFromJsonElement(AudioVariant.serializer(), getValue("variant"))

private fun Entry.encode() = buildJsonObject {
    put("track", json.encodeToJsonElement(Track.serializer(), track)); put("variant", json.encodeToJsonElement(AudioVariant.serializer(), variant))
    put("directory", directory); put("token", token); put("status", status.name)
    total?.let { put("total", it) }; validator?.let { put("validator", it) }
    saved?.let { file -> put("saved", buildJsonObject {
        put("variant", json.encodeToJsonElement(AudioVariant.serializer(), file.variant)); put("directory", file.directory)
        put("name", file.name); put("size", file.size); put("modified", file.modified)
    }) }
}

private fun JsonObject.entry(): Entry {
    val saved = get("saved")?.jsonObject?.let {
        require(mediaPattern.matches(it.text("name")))
        SavedFile(it.variant(), it.text("directory"), it.text("name"), it.number("size"), it.number("modified"))
    }
    val token = text("token"); require(tokenPattern.matches(token))
    val status = when (val value = DownloadStatus.valueOf(text("status"))) {
        DownloadStatus.DOWNLOADING, DownloadStatus.EXPIRED -> DownloadStatus.WAITING
        else -> value
    }
    val bytes = if (status == DownloadStatus.COMPLETED) requireNotNull(saved).size else 0L
    return Entry(json.decodeFromJsonElement(Track.serializer(), getValue("track")), variant(), text("directory"), token,
        status, bytes, get("total")?.jsonPrimitive?.long, get("validator")?.jsonPrimitive?.content,
        if (status == DownloadStatus.FAILED) DownloadFailure(Res.string.offline_incomplete) else null, saved)
}

private class FileDisk(root: String, owner: String) : DownloadDisk {
    private val fs = FileSystem.SYSTEM
    private val folder = "mochiplay-offline/$owner"
    private val metadata = root.toPath() / folder
    private val index = metadata / "index.json"
    private val backup = metadata / "index.bak"
    private val temp = metadata / "index.new"
    private val client = HttpClient { install(HttpTimeout) { connectTimeoutMillis = 12_000; socketTimeoutMillis = 12_000 } }
    override var allowed = emptySet<String>()

    private fun file(directory: String, name: String): Path {
        if (directory !in allowed) throw DownloadError(Res.string.offline_location_unavailable)
        return directory.toPath() / folder / name
    }
    private fun partial(row: Entry) = file(row.directory, "${row.token}.part")
    private fun media(saved: SavedFile) = file(saved.directory, saved.name)
    private fun metadata(path: Path) = fs.metadataOrNull(path)

    override fun load(): Index? {
        val from = when { fs.exists(index) -> index; fs.exists(backup) -> backup; else -> return null }
        val obj = json.parseToJsonElement(fs.read(from) { readUtf8() }).jsonObject
        return Index(obj.text("directory"), obj.number("budget"), obj.getValue("entries").jsonArray.map { it.jsonObject.entry() })
    }

    override fun save(index: Index) {
        val encoded = buildJsonObject {
            put("directory", index.directory); put("budget", index.budget)
            put("entries", buildJsonArray { index.entries.forEach { add(it.encode()) } })
        }
        fs.createDirectories(metadata)
        fs.write(temp) { writeUtf8(encoded.toString()) }
        if (fs.exists(this.index)) { fs.delete(backup, mustExist = false); fs.atomicMove(this.index, backup) }
        try { fs.atomicMove(temp, this.index) } catch (failure: Exception) {
            if (fs.exists(backup)) fs.atomicMove(backup, this.index)
            throw DownloadError(Res.string.offline_save_failed)
        }
        fs.delete(backup, mustExist = false)
    }

    override fun clean(keep: Collection<Entry>) {
        val names = buildSet { keep.forEach { row -> if (row.pending) add("${row.token}.part"); row.saved?.let { add(it.name) } } }
        allowed.forEach { root ->
            val directory = root.toPath() / folder
            if (fs.exists(directory)) fs.list(directory).forEach { if (it.name !in names && mediaPattern.matches(it.name)) fs.delete(it, false) }
        }
    }

    override fun available(directory: String) = if (directory in allowed) usableSpace(directory) else null
    override fun partialSize(entry: Entry) = if (entry.directory in allowed) metadata(partial(entry))?.size ?: 0L else 0L
    override fun playable(saved: SavedFile): PlayTarget.File? {
        val path = media(saved); val info = metadata(path) ?: return null
        if (!info.isRegularFile || saved.size <= 0 || info.size != saved.size || info.lastModifiedAtMillis != saved.modified) return null
        return PlayTarget.File(fileUri(path))
    }
    override fun deletePartial(entry: Entry) { if (entry.directory in allowed) fs.delete(partial(entry), false) }
    override fun delete(saved: SavedFile) { if (saved.directory in allowed) fs.delete(media(saved), false) }
    override fun revoke() {
        clean(emptyList()); fs.delete(index, false); fs.delete(backup, false); fs.delete(temp, false)
        allowed.forEach { root -> fs.delete(root.toPath() / folder, false) }
    }

    override suspend fun transfer(source: String, entry: Entry, begin: (Long, Long?, String?) -> Long, progress: (Long) -> Unit): String {
        currentCoroutineContext().ensureActive()
        val part = partial(entry); val offset = metadata(part)?.size ?: 0L
        when {
            source.startsWith("file:", true) -> {
                val original = fileUrlPath(source); val info = metadata(original) ?: throw DownloadError(Res.string.offline_bad_source)
                val size = info.size ?: 0L; val validator = "file:$size:${info.lastModifiedAtMillis ?: 0L}"
                val start = if (validator == entry.validator && offset <= size) offset else 0L
                fs.source(original).buffer().use { input -> input.skip(start); copy(input, part, start, size, validator, begin, progress, true) }
            }
            source.startsWith("http://", true) || source.startsWith("https://", true) -> http(source, entry, part, offset, begin, progress)
            else -> throw DownloadError(Res.string.offline_bad_source)
        }
        return source.substringBefore('?').substringAfterLast('.', "").lowercase().takeIf {
            it in setOf("m4a", "mp4", "mp3", "flac", "aac", "wav", "opus", "ogg", "webm", "mkv", "alac")
        } ?: "media"
    }

    private suspend fun http(source: String, row: Entry, part: Path, offset: Long, begin: (Long, Long?, String?) -> Long, progress: (Long) -> Unit) {
        var start = offset.takeIf { row.total == null || it < row.total } ?: 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            var retry = false
            client.prepareGet(source) {
                header(HttpHeaders.AcceptEncoding, "identity")
                if (start > 0) { header(HttpHeaders.Range, "bytes=$start-"); row.validator?.let { header(HttpHeaders.IfRange, it) } }
            }.execute { response ->
                val validator = response.headers[HttpHeaders.ETag]?.takeUnless { it.startsWith("W/") }
                    ?: response.headers[HttpHeaders.LastModified]
                val total: Long?
                when (response.status.value) {
                    200 -> { start = 0; total = response.headers[HttpHeaders.ContentLength]?.toLongOrNull() ?: row.variant.bytes }
                    206 -> {
                        val range = rangePattern.matchEntire(response.headers[HttpHeaders.ContentRange].orEmpty())?.groupValues
                        total = range?.get(3)?.toLongOrNull()
                        if (total == null || range[1].toLongOrNull() != start || range[2].toLongOrNull() != total - 1 ||
                            start > 0 && ((row.total != null && row.total != total) ||
                                (row.validator != null && validator != null && row.validator != validator))) {
                            if (start == 0L) throw DownloadError(Res.string.offline_invalid_range)
                            start = 0; retry = true; return@execute
                        }
                    }
                    416 -> { if (start == 0L) throw DownloadError(Res.string.offline_version_changed); start = 0; retry = true; return@execute }
                    401, 403 -> throw DownloadError(Res.string.offline_sign_in_again)
                    else -> throw DownloadError(Res.string.offline_request_failed, response.status.value)
                }
                copy(response.bodyAsChannel(), part, start, total, validator, begin, progress)
            }
            if (!retry) return
        }
    }
    private suspend fun copy(input: BufferedSource, part: Path, offset: Long, total: Long?, validator: String?, begin: (Long, Long?, String?) -> Long,
        progress: (Long) -> Unit, local: Boolean) = copyPump(part, offset, total, validator, begin, progress, local) { buffer -> input.read(buffer) }

    private suspend fun copy(input: ByteReadChannel, part: Path, offset: Long, total: Long?, validator: String?, begin: (Long, Long?, String?) -> Long,
        progress: (Long) -> Unit) = copyPump(part, offset, total, validator, begin, progress, false) { buffer -> input.readAvailable(buffer) }

    private suspend inline fun copyPump(part: Path, offset: Long, total: Long?, validator: String?, begin: (Long, Long?, String?) -> Long,
        progress: (Long) -> Unit, local: Boolean, crossinline read: suspend (ByteArray) -> Int) {
        val budget = begin(offset, total, validator); val parent = requireNotNull(part.parent); fs.createDirectories(parent)
        val free = usableSpace(parent.toString()); if (total != null && free != null && total - offset > free) throw DownloadError(Res.string.offline_not_enough_space)
        val chunk = if (local && total != null) (total / 32).coerceIn(4096, 128 * 1024).toInt() else 64 * 1024
        val buffer = ByteArray(chunk); var bytes = offset; var ticks = 0
        val sink = (if (offset > 0) fs.appendingSink(part) else fs.sink(part)).buffer()
        sink.use { output ->
            while (true) {
                currentCoroutineContext().ensureActive(); val count = read(buffer); if (count < 0) break; if (count == 0) continue
                if (bytes + count > budget) throw DownloadError(Res.string.offline_over_budget)
                if (total != null && bytes + count > total) throw DownloadError(Res.string.offline_wrong_size)
                output.write(buffer, 0, count); bytes += count
                if (++ticks >= 8) { progress(bytes); ticks = 0 }
            }
            output.flush()
        }
        if (bytes <= 0 || total != null && total != bytes) throw DownloadError(Res.string.offline_incomplete_file)
        progress(bytes)
    }

    override fun finish(entry: Entry, extension: String): SavedFile {
        val part = partial(entry); val target = file(entry.directory, "${entry.token}.$extension")
        if ((metadata(part)?.size ?: 0L) != entry.bytes) throw DownloadError(Res.string.offline_write_failed)
        fs.delete(target, false); runCatching { fs.atomicMove(part, target) }.getOrElse { throw DownloadError(Res.string.offline_write_failed) }
        val info = requireNotNull(metadata(target))
        return SavedFile(entry.variant, entry.directory, target.name, info.size ?: 0L, info.lastModifiedAtMillis ?: 0L)
    }

    private fun fileUrlPath(value: String): Path {
        var path = value.substringAfter("file:").substringBefore('?').substringBefore('#').decodeURLPart()
        if (path.startsWith("///")) path = path.drop(2)
        if (path.length >= 3 && path[0] == '/' && path[2] == ':') path = path.drop(1)
        return path.toPath()
    }
    private fun fileUri(path: Path): String {
        val value = path.toString().replace('\\', '/')
        val encoded = buildString(value.length) {
            for (byte in value.encodeToByteArray()) {
                val char = byte.toInt() and 0xff
                if (char in 'a'.code..'z'.code || char in 'A'.code..'Z'.code || char in '0'.code..'9'.code ||
                    char == '-'.code || char == '.'.code || char == '_'.code || char == '~'.code || char == '/'.code || char == ':'.code) {
                    append(char.toChar())
                } else {
                    append('%')
                    append("0123456789ABCDEF"[char ushr 4])
                    append("0123456789ABCDEF"[char and 0x0f])
                }
            }
        }
        return if (value.length > 1 && value[1] == ':') "file:///$encoded" else "file://$encoded"
    }
}
