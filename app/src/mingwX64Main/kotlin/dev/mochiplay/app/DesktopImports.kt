@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package dev.mochiplay.app

import dev.mochiplay.provider.AudioFormat
import dev.mochiplay.provider.ImportedFile
import kotlinx.cinterop.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okio.Buffer
import okio.FileSystem
import okio.Path
import platform.windows.*
import kotlin.time.TimeSource

private val videoTypes = setOf("mp4", "mov", "m4v", "mkv", "webm", "avi")
internal val mediaExtensions = setOf(
    "mp3", "m4a", "m4b", "flac", "aac", "ogg", "opus", "wav", "aif", "aiff", "wma", "ape", "wv", "alac", "oga",
) + videoTypes
private val fs = FileSystem.SYSTEM

internal suspend fun importMedia(selection: List<Path>, covers: Path): List<ImportedFile> {
    if (selection.isEmpty()) return emptyList()
    val context = currentCoroutineContext()
    val pending = ArrayDeque(selection)
    val seen = mutableSetOf<String>()
    val result = mutableListOf<ImportedFile>()
    val probe = NativeMpv(probe = true)
    try {
        while (pending.isNotEmpty()) {
            context.ensureActive()
            val path = pending.removeFirst()
            if (!seen.add(path.toString().lowercase())) continue
            val attrs = GetFileAttributesW(path.toString())
            if (attrs == INVALID_FILE_ATTRIBUTES) continue
            if (attrs.toInt() and FILE_ATTRIBUTE_DIRECTORY != 0) {
                // Do not recurse into symlinks or junctions; they can point back to an ancestor.
                if (attrs.toInt() and FILE_ATTRIBUTE_REPARSE_POINT == 0) fs.listOrNull(path)?.let(pending::addAll)
                continue
            }
            val ext = path.name.substringAfterLast('.', "").lowercase()
            if (ext !in mediaExtensions) continue
            val pcm = readPcmWave(path)
            val reader = if (pcm == null && probe.inspect(path)) probe else null
            val parent = path.parent ?: continue
            val stem = path.name.substringBeforeLast('.')
            val cover = listOf(stem, "cover", "folder").firstNotNullOfOrNull { name ->
                listOf("jpg", "jpeg", "png", "webp").firstNotNullOfOrNull { suffix ->
                    (parent / "$name.$suffix").takeIf { fs.metadataOrNull(it)?.isRegularFile == true }
                }
            } ?: embeddedCover(path, ext, covers)
            val lyrics = listOf("ttml", "lrc", "txt").firstNotNullOfOrNull { readLyrics(parent / "$stem.$it") }
            val format = pcm?.format ?: reader?.streamFormat() ?: AudioFormat()
            result += ImportedFile(
                uri = path.fileUri(), title = reader.tag("title") ?: stem,
                artist = reader.tag("artist") ?: reader.tag("album_artist").orEmpty(),
                album = reader.tag("album").orEmpty(), cover = cover?.toString(),
                durationMs = pcm?.durationMs ?: reader?.millis("duration") ?: 0,
                format = if (ext == "flac") format.copy(bitDepth = flacDepth(path)) else format,
                lyrics = lyrics ?: reader.tag("lyrics") ?: reader.tag("lyrics-eng"), video = ext in videoTypes,
            )
        }
    } finally { probe.close() }
    return result
}

private suspend fun NativeMpv.inspect(path: Path): Boolean {
    if (!command("loadfile", path.toString(), "replace")) return false
    val context = currentCoroutineContext()
    val begin = TimeSource.Monotonic.markNow()
    // The previous file's END_FILE may still be queued. Ignore it until this file actually starts.
    var started = false
    while (begin.elapsedNow().inWholeSeconds < 5) {
        context.ensureActive()
        when (event(0.05).type) {
            MpvEvent.START -> started = true
            MpvEvent.LOADED -> if (started) return true
            MpvEvent.END -> if (started) return false
        }
    }
    command("stop")
    return false
}

private fun NativeMpv?.tag(key: String) = this?.get("metadata/by-key/$key")?.trim()?.takeIf { it.isNotEmpty() }

private fun readLyrics(path: Path): String? = runCatching {
    if ((fs.metadataOrNull(path)?.size ?: 0L) !in 1L..2_097_152L) return null
    val data = fs.read(path) { readByteArray() }
    val decoded = when {
        data.size >= 2 && data[0] == (-1).toByte() && data[1] == (-2).toByte() -> data.utf16(true)
        data.size >= 2 && data[0] == (-2).toByte() && data[1] == (-1).toByte() -> data.utf16(false)
        else -> runCatching { data.decodeToString(throwOnInvalidSequence = true) }.getOrElse { data.gb18030() }
    }
    decoded.removePrefix("\uFEFF").takeIf { it.isNotBlank() }
}.getOrNull()

private fun ByteArray.utf16(le: Boolean) = CharArray(size / 2) { index ->
    val a = this[2 * index].toInt() and 0xff
    val b = this[2 * index + 1].toInt() and 0xff
    (if (le) a + (b shl 8) else b + (a shl 8)).toChar()
}.concatToString()

private fun ByteArray.gb18030(): String = memScoped {
    // platform.windows' String overload would first transform the raw GB18030 input into UTF-8.
    val decode = checkNotNull(GetProcAddress(GetModuleHandleW("kernel32.dll"), "MultiByteToWideChar"))
        .reinterpret<CFunction<(UInt, UInt, CPointer<ByteVar>?, Int, CPointer<UShortVar>?, Int) -> Int>>()
    val chars = allocArray<UShortVar>(size + 1)
    val count = this@gb18030.usePinned { decode(54936u, 0u, it.addressOf(0), size, chars, size) }
    chars[count] = 0u
    chars.toKString()
}

private const val HEX = "0123456789ABCDEF"

private fun Path.fileUri(): String = buildString {
    val path = this@fileUri.toString().replace('\\', '/')
    append(if (path.startsWith("//")) "file://" else "file:///")
    for (byte in path.encodeToByteArray()) {
        val n = byte.toInt() and 0xff
        val c = n.toChar()
        if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "-._~/:") append(c)
        else append('%').append(HEX[n shr 4]).append(HEX[n and 15])
    }
}

internal fun windowsFilePath(uri: String): String? {
    if (!uri.startsWith("file:/", ignoreCase = true)) return null
    val raw = uri.substring(5).removePrefix("//")
    val bytes = Buffer()
    var i = 0
    while (i < raw.length) {
        val end = raw.indexOf('%', i).takeIf { it >= 0 } ?: raw.length
        bytes.writeUtf8(raw, i, end)
        if (end == raw.length) break
        if (end + 2 >= raw.length) return null
        val hi = raw[end + 1].digitToIntOrNull(16) ?: return null
        val lo = raw[end + 2].digitToIntOrNull(16) ?: return null
        bytes.writeByte(hi * 16 + lo)
        i = end + 3
    }
    val path = bytes.readUtf8().replace('/', '\\')
    if ('\u0000' in path) return null
    if (path.startsWith("\\\\") && !path.startsWith("\\\\.\\") && !path.startsWith("\\\\?\\")) return path
    val drive = path.removePrefix("\\")
    return drive.takeIf { it.length > 3 && it[0].isLetter() && it[1] == ':' && it[2] == '\\' }
}
