package dev.mochiplay.app

import android.content.Context
import android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.OpenableColumns
import dev.mochiplay.provider.AudioFormat
import dev.mochiplay.provider.ImportedFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.util.UUID

/** All SAF and tag work runs on IO. A tree needs one grant, not one per descendant. */
internal class MusicDocuments(private val context: Context) {
    private val resolver = context.contentResolver
    private val preferences = context.getSharedPreferences("music-documents", Context.MODE_PRIVATE)
    private val covers = File(context.filesDir, "local/covers")
    private val sidecars = listOf("ttml", "lrc", "txt")
    private val media = setOf("mp3", "m4a", "aac", "ogg", "opus", "wav", "flac", "mka", "mp4", "mkv", "webm", "mov", "m4v")

    private data class Entry(val uri: Uri, val parent: String, val name: String, val mime: String?) {
        val extension = name.substringAfterLast('.', "").lowercase()
        val stem = name.substringBeforeLast('.')
        val key = parent to stem.lowercase()
    }

    suspend fun read(selection: List<Uri>, directory: Boolean): List<ImportedFile> {
        val documents = selection.distinct().filter { it.scheme == "content" }
        val entries = if (directory) {
            val tree = documents.singleOrNull() ?: return emptyList()
            accessible { walk(tree) } ?: return emptyList()
        } else {
            documents.mapNotNull { uri -> accessible { describe(uri) } }
        }
        val lyrics = entries.filter { it.extension in sidecars }.groupBy { it.key }
        val results = entries.filter { it.isMedia() }.mapNotNull { file ->
            currentCoroutineContext().ensureActive()
            val text = lyrics[file.key]?.sortedBy { sidecars.indexOf(it.extension) }
                ?.firstNotNullOfOrNull { accessible { readLyrics(it.uri) } }
            val item = accessible { readMedia(file, text) } ?: return@mapNotNull null
            if (!directory && !retain(file.uri)) return@mapNotNull null
            item
        }
        if (directory && results.isNotEmpty() && !retain(documents.single())) return emptyList()
        return results
    }

    private fun Entry.isMedia() = extension !in sidecars && (extension in media ||
        mime?.startsWith("audio/") == true || mime?.startsWith("video/") == true)

    private fun describe(uri: Uri): Entry? {
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: return null
        val parent = uri.lastPathSegment.orEmpty().substringBeforeLast('/', "")
        return Entry(uri, "${uri.authority}:$parent", name, resolver.getType(uri))
    }

    private suspend fun walk(tree: Uri): List<Entry> = buildList {
        val remaining = ArrayDeque<String>()
        val visited = mutableSetOf<String>()
        remaining.add(DocumentsContract.getTreeDocumentId(tree))
        val fields = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
        while (remaining.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            val parent = remaining.removeFirst()
            if (!visited.add(parent)) continue
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent)
            accessible {
                resolver.query(children, fields, null, null, null)?.use { cursor ->
                    while (cursor.moveToNext()) {
                        val id = cursor.getString(0) ?: continue
                        val name = cursor.getString(1) ?: continue
                        val mime = cursor.getString(2)
                        if (mime == Document.MIME_TYPE_DIR) remaining.add(id)
                        else add(Entry(DocumentsContract.buildDocumentUriUsingTree(tree, id), parent, name, mime))
                    }
                }
            }
        }
    }

    private fun retain(uri: Uri): Boolean = accessible {
        resolver.takePersistableUriPermission(uri, FLAG_GRANT_READ_URI_PERMISSION)
        val grants = preferences.getStringSet("read", emptySet()).orEmpty()
        preferences.edit().putStringSet("read", grants + uri.toString()).apply()
        true
    } ?: false

    fun revoke() {
        val grants = preferences.getStringSet("read", emptySet()).orEmpty()
        for (uri in grants) accessible {
            resolver.releasePersistableUriPermission(Uri.parse(uri), FLAG_GRANT_READ_URI_PERMISSION)
        }
        preferences.edit().remove("read").apply()
        covers.deleteRecursively()
    }

    private fun readLyrics(uri: Uri): String? = resolver.openInputStream(uri)?.buffered()?.use { input ->
        var bytes = ByteArray(8192)
        var count = 0
        while (true) {
            if (count == bytes.size) {
                if (count == 2 * 1024 * 1024) {
                    if (input.read() != -1) return null
                    break
                }
                bytes = bytes.copyOf(count * 2)
            }
            val next = input.read(bytes, count, bytes.size - count)
            if (next < 0) break
            count += next
        }
        val charset = when ((bytes[0].toInt() and 255) * 256 + (bytes[1].toInt() and 255)) {
            0xFFFE, 0xFEFF -> Charsets.UTF_16
            else -> Charsets.UTF_8
        }
        String(bytes, 0, count, charset).removePrefix("\uFEFF").takeIf { it.isNotBlank() }
    }

    private fun readMedia(file: Entry, lyrics: String?): ImportedFile? {
        val tags = MediaMetadataRetriever()
        try {
            tags.setDataSource(context, file.uri)
            fun tag(key: Int) = tags.extractMetadata(key)?.trim()?.takeIf { it.isNotEmpty() }
            val video = tag(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes"
            if (!video && tag(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) != "yes") return null
            val audio = accessible { audioTrack(file.uri) }
            val sampleRate = audio?.number(MediaFormat.KEY_SAMPLE_RATE) ?: if (Build.VERSION.SDK_INT >= 31)
                tag(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)?.toIntOrNull() else null
            val bits = if (Build.VERSION.SDK_INT >= 31)
                tag(MediaMetadataRetriever.METADATA_KEY_BITS_PER_SAMPLE)?.toIntOrNull()?.takeIf { it > 0 } else null
            val format = if (audio == null && video) AudioFormat() else describeAudio(
                audio?.getString(MediaFormat.KEY_MIME) ?: file.mime, sampleRate,
                bits ?: audio?.number("pcm-encoding")?.let(::pcmBits), audio?.number(MediaFormat.KEY_CHANNEL_COUNT),
                audio?.number(MediaFormat.KEY_BIT_RATE) ?: if (!video)
                    tag(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull() else null
            )
            return ImportedFile(uri = file.uri.toString(), title = tag(MediaMetadataRetriever.METADATA_KEY_TITLE) ?: file.stem,
                artist = tag(MediaMetadataRetriever.METADATA_KEY_ARTIST) ?: tag(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST).orEmpty(),
                album = tag(MediaMetadataRetriever.METADATA_KEY_ALBUM).orEmpty(),
                cover = accessible { tags.embeddedPicture?.let { saveCover(file.uri, it) } },
                durationMs = tag(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L,
                format = format, lyrics = lyrics, video = video)
        } finally {
            tags.release()
        }
    }

    private fun MediaFormat.number(key: String) = if (containsKey(key)) getInteger(key).takeIf { it > 0 } else null

    private fun audioTrack(uri: Uri): MediaFormat? {
        val source = MediaExtractor()
        try {
            source.setDataSource(context, uri, null)
            return (0 until source.trackCount).asSequence().map(source::getTrackFormat)
                .firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
        } finally {
            source.release()
        }
    }

    private fun saveCover(uri: Uri, data: ByteArray): String? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, options)
        options.inJustDecodeBounds = false
        options.inSampleSize = 1
        while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 1024) {
            options.inSampleSize *= 2
        }
        val image = BitmapFactory.decodeByteArray(data, 0, data.size, options) ?: return null
        try {
            covers.mkdirs()
            val file = File(covers, "${UUID.nameUUIDFromBytes(uri.toString().encodeToByteArray())}.jpg")
            return if (file.outputStream().use { image.compress(Bitmap.CompressFormat.JPEG, 90, it) }) file.absolutePath else null
        } finally {
            image.recycle()
        }
    }

    // A removed or malformed document must not prevent other selected files from being imported.
    private inline fun <T> accessible(block: () -> T): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: IOException) {
        null
    } catch (_: RuntimeException) {
        null
    }
}
