package dev.mochiplay.app

import dev.mochiplay.provider.AudioFormat
import dev.mochiplay.provider.ImportedFile
import dev.mochiplay.provider.Quality
import dev.mochiplay.provider.Spatial
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.util.UUID
import java.util.logging.Level
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.jaudiotagger.audio.AudioFile
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.audio.AudioHeader
import org.jaudiotagger.audio.mp4.atom.Mp4BoxHeader
import org.jaudiotagger.audio.mp4.atom.Mp4MvhdBox
import org.jaudiotagger.tag.FieldKey
import org.jaudiotagger.tag.Tag

// The library otherwise prints file paths and every parsed FLAC block to the system log.
private val tagReader = AudioFileIO.getDefaultAudioFileIO().also { AudioFileIO.logger.level = Level.OFF }
private val videoTypes = setOf("mp4", "mov", "m4v", "mkv", "webm", "avi")
private val audioTypes = setOf(
    "mp3", "m4a", "m4b", "flac", "aac", "ogg", "opus", "wav", "aif", "aiff", "wma", "ape", "wv", "alac", "oga",
)

internal fun isMediaFile(file: File): Boolean = file.extension.lowercase().let { it in audioTypes || it in videoTypes }

internal suspend fun importMedia(selection: List<File>, covers: File): List<ImportedFile> {
    val context = currentCoroutineContext()
    return selection.asSequence().flatMap { selected ->
        selected.walkTopDown().onEnter { !Files.isSymbolicLink(it.toPath()) }
    }.onEach { context.ensureActive() }
        .filter { it.isFile && isMediaFile(it) && it.canRead() }
        .distinct()
        .map { it.importTrack(covers) }
        .toList()
}

private fun File.importTrack(covers: File): ImportedFile {
    // Some playable formats have no tag reader. Keep the original file available to mpv.
    val video = extension.lowercase() in videoTypes
    val audio = if (video) null else readTags()
    val tag = audio?.tag
    val header = audio?.audioHeader
    val image = listOf(nameWithoutExtension, "cover", "folder").firstNotNullOfOrNull { name ->
        listOf("jpg", "jpeg", "png", "webp").firstNotNullOfOrNull { ext ->
            File(parentFile, "$name.$ext").takeIf { it.isFile }
        }
    }
    val lyrics = listOf("ttml", "lrc", "txt").firstNotNullOfOrNull { ext ->
        File(parentFile, "$nameWithoutExtension.$ext").readLyrics()
    }
    return ImportedFile(
        uri = toURI().toASCIIString(),
        title = tag.text(FieldKey.TITLE) ?: nameWithoutExtension,
        artist = tag.text(FieldKey.ARTIST) ?: tag.text(FieldKey.ALBUM_ARTIST).orEmpty(),
        album = tag.text(FieldKey.ALBUM).orEmpty(),
        cover = image?.absolutePath ?: tag?.embeddedCover(covers, this),
        durationMs = if (video) movieDurationMs() else header?.preciseTrackLength?.toMillis() ?: 0,
        format = header?.formatInfo() ?: AudioFormat(),
        lyrics = lyrics ?: tag.text(FieldKey.LYRICS),
        video = video,
    )
}

private fun Double.toMillis(): Long = if (isFinite() && this > 0) (this * 1000).toLong() else 0

// AudioFileIO deliberately rejects video. Read just the movie header without opening a second player.
private fun File.movieDurationMs(): Long {
    if (extension.lowercase() !in setOf("mp4", "mov", "m4v")) return 0
    return runCatching {
        inputStream().channel.use { channel ->
            Mp4BoxHeader.seekWithinLevel(channel, "moov") ?: return 0
            val header = Mp4BoxHeader.seekWithinLevel(channel, "mvhd") ?: return 0
            val bytes = ByteBuffer.allocate(32)
            if (channel.read(bytes) != bytes.capacity()) return 0
            Mp4MvhdBox(header, bytes).preciseLength.toMillis()
        }
    }.getOrDefault(0)
}

private fun File.readTags(): AudioFile? = runCatching { tagReader.readFile(this) }.getOrNull()

private fun Tag?.text(key: FieldKey): String? =
    runCatching { this?.getFirst(key)?.trim()?.takeIf { it.isNotEmpty() } }.getOrNull()

private fun Tag.embeddedCover(covers: File, track: File): String? = runCatching {
    val art = firstArtwork?.takeUnless { it.isLinked } ?: return null
    val bytes = art.binaryData?.takeIf { it.size in 1..12_582_912 } ?: return null
    val ext = when (art.mimeType?.lowercase()) {
        "image/png" -> "png"
        "image/webp" -> "webp"
        "image/jpeg", "image/jpg" -> "jpg"
        else -> return null
    }
    covers.mkdirs()
    val id = UUID.nameUUIDFromBytes(track.absolutePath.toByteArray())
    File(covers, "$id.$ext").apply { writeBytes(bytes) }.absolutePath
}.getOrNull()

private fun File.readLyrics(): String? = runCatching {
    if (!isFile || length() !in 1..2_097_152) return null
    val bytes = readBytes()
    val text = when {
        bytes.size >= 2 && bytes[0] == 0xff.toByte() && bytes[1] == 0xfe.toByte() -> bytes.toString(Charsets.UTF_16LE)
        bytes.size >= 2 && bytes[0] == 0xfe.toByte() && bytes[1] == 0xff.toByte() -> bytes.toString(Charsets.UTF_16BE)
        else -> runCatching { bytes.decodeToString(throwOnInvalidSequence = true) }
            .getOrElse { bytes.toString(charset("GB18030")) }
    }
    text.removePrefix("\uFEFF").takeIf { it.isNotBlank() }
}.getOrNull()

// A 24-bit FLAC is often decoded into a 32-bit PCM container. Read its actual source depth instead.
internal fun File.sourceInfo(): AudioFormat? = runCatching {
    if (extension.lowercase() in videoTypes) return null
    val audio = if (isMediaFile(this)) readTags() else tagReader.readFileMagic(this)
    audio?.audioHeader?.formatInfo()
}.getOrNull()

private fun AudioHeader.formatInfo(): AudioFormat {
    val hz = sampleRateAsNumber.takeIf { it > 0 }
    val count = when (val channelText = channels?.lowercase()) {
        "mono" -> 1
        "stereo", "joint stereo", "dual channel" -> 2
        else -> channelText?.toIntOrNull()?.takeIf { it > 0 }
    }
    val codec = encodingType?.let { name ->
        listOf("FLAC", "ALAC", "AAC", "MP3", "Opus", "Vorbis", "PCM").find { name.contains(it, true) } ?: name
    }
    return AudioFormat(
        quality = if (isLossless) losslessQuality(hz) else null,
        codec = codec,
        sampleRate = hz,
        bitDepth = bitsPerSample.takeIf { isLossless && it > 0 },
        bitrate = bitRateAsNumber.takeIf { it in 1..2_000_000 }?.times(1000)?.toInt(),
        channels = count,
        spatial = spatialLayout(count),
    )
}

internal fun losslessQuality(hz: Int?): Quality = if (hz != null && hz > 48_000) Quality.HI_RES else Quality.LOSSLESS

internal fun spatialLayout(channels: Int?): Spatial? = when (channels) {
    2 -> Spatial.STEREO
    6, 8 -> Spatial.SURROUND
    else -> null
}
