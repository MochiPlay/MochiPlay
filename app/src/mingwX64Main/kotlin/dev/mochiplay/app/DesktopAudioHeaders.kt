package dev.mochiplay.app

import dev.mochiplay.provider.AudioFormat
import okio.Buffer
import okio.BufferedSource
import okio.FileSystem
import okio.Path
import okio.ByteString.Companion.toByteString
import okio.buffer
import okio.use

/** The bundled FFmpeg lacks a WAV demuxer. Give mpv only the PCM data, never the RIFF header. */
internal data class PcmWave(
    val start: Long, val end: Long, val encoding: String, val channels: Int, val sampleRate: Int, val bits: Int,
) {
    val durationMs get() = (end - start) * 1000 / (channels * (bits / 8) * sampleRate)
    val format get() = AudioFormat(
        quality = losslessQuality(sampleRate), codec = "PCM", channels = channels, sampleRate = sampleRate,
        bitDepth = bits, spatial = spatialLayout(channels), bitrate = channels * bits * sampleRate,
    )
}

internal fun readPcmWave(path: Path): PcmWave? {
    if (!path.name.endsWith(".wav", ignoreCase = true)) return null
    return runCatching {
        FileSystem.SYSTEM.openReadOnly(path).use { file ->
            val length = file.size()
            file.source().buffer().use { input ->
                if (input.readUtf8(4) != "RIFF") return null
                input.skip(4)
                if (input.readUtf8(4) != "WAVE") return null
                var offset = 12L
                var rate = 0
                var channels = 0
                var bits = 0
                var format = 0
                while (offset + 8 <= length && offset < 16_777_216) {
                    val id = input.readUtf8(4)
                    val size = input.readIntLe().toUInt().toLong()
                    offset += 8
                    if (offset + size > length) return null
                    when (id) {
                        "fmt " -> {
                            if (size !in 16L..4096L) return null
                            val fmt = Buffer().write(input.readByteArray(size))
                            format = fmt.readShortLe().toInt() and 0xffff
                            channels = fmt.readShortLe().toInt()
                            rate = fmt.readIntLe()
                            fmt.skip(6)
                            bits = fmt.readShortLe().toInt()
                            if (format == 0xfffe && size >= 40) {
                                fmt.skip(8)
                                format = fmt.readShortLe().toInt()
                            }
                        }
                        "data" -> {
                            if (channels !in 1..8 || rate !in 1..768_000 || size == 0L) return null
                            val encoding = when {
                                format == 1 && bits == 8 -> "u8"
                                format == 1 && bits in listOf(16, 24, 32) -> "s${bits}le"
                                format == 3 && bits == 32 -> "floatle"
                                else -> return null
                            }
                            return PcmWave(offset, offset + size, encoding, channels, rate, bits)
                        }
                        else -> {
                            if (size > 16_777_216) return null
                            input.skip(size)
                        }
                    }
                    if (size % 2 != 0L) input.skip(1)
                    offset += size + size % 2
                }
                null
            }
        }
    }.getOrNull()
}

internal fun flacDepth(path: Path): Int? = runCatching {
    FileSystem.SYSTEM.read(path) {
        if (readUtf8(4) != "fLaC" || readByte().toInt() and 0x7f != 0) return null
        // STREAMINFO packs sample rate, channel count and bit depth into 28 bits.
        skip(13)
        ((readInt() ushr 4) and 31) + 1
    }
}.getOrNull()

private const val MAX_ART = 12_582_912L

/** Read encoded artwork without decoding it or loading the entire recording into memory. */
internal fun embeddedCover(path: Path, type: String, covers: Path): Path? = runCatching {
    val fs = FileSystem.SYSTEM
    val image = when (type) {
        "flac" -> fs.read(path) { flacArt() }
        "mp3" -> fs.read(path) { id3Art() }
        "m4a", "m4b", "alac", "mp4", "m4v" -> fs.openReadOnly(path).use { file ->
            var start = 0L
            var limit = file.size()
            for (name in listOf("moov", "udta", "meta", "ilst", "covr", "data")) {
                var found = false
                while (start + 8 <= limit) {
                    val header = file.source(start).buffer().use { input ->
                        val size = input.readInt().toUInt().toLong()
                        val id = input.readUtf8(4)
                        if (size == 1L) Triple(id, input.readLong(), 16) else Triple(id, size, 8)
                    }
                    val (id, size, head) = header
                    if (size < head || size > limit - start) return null
                    if (id == name) {
                        limit = start + size
                        start += head + when (id) { "meta" -> 4; "data" -> 8; else -> 0 }
                        found = true
                        break
                    }
                    start += size
                }
                if (!found) return null
            }
            if (limit - start !in 1..MAX_ART) return null
            file.source(start).buffer().use { it.readByteArray(limit - start) }
        }
        else -> null
    } ?: return null
    val bytes = image.toByteString()
    val suffix = when {
        bytes.size < 12 -> return null
        image[0] == (-1).toByte() && image[1] == (-40).toByte() -> "jpg"
        image[0] == (-119).toByte() && image.decodeToString(1, 4) == "PNG" -> "png"
        image.decodeToString(0, 4) == "RIFF" && image.decodeToString(8, 12) == "WEBP" -> "webp"
        else -> return null
    }
    fs.createDirectories(covers)
    val target = covers / "${bytes.md5().hex()}.$suffix"
    if (fs.metadataOrNull(target)?.size != bytes.size.toLong()) fs.write(target) { write(bytes) }
    target
}.getOrNull()

private fun BufferedSource.flacArt(): ByteArray? {
    if (readUtf8(4) != "fLaC") return null
    var scanned = 0L
    while (scanned < MAX_ART * 2) {
        val block = readInt()
        val length = (block and 0xffffff).toLong()
        if (block ushr 24 and 0x7f == 6 && length <= MAX_ART + 65536) {
            val picture = Buffer().write(readByteArray(length))
            picture.skip(4)
            repeat(2) { picture.skip(picture.readInt().toUInt().toLong()) }
            picture.skip(16)
            val size = picture.readInt().toLong()
            if (size !in 1..MAX_ART || size > picture.size) return null
            return picture.readByteArray(size)
        }
        if (block < 0) return null
        scanned += length + 4
        skip(length)
    }
    return null
}

private fun BufferedSource.id3Art(): ByteArray? {
    if (readUtf8(3) != "ID3") return null
    val version = readByte().toInt()
    if (version !in 3..4) return null
    skip(1)
    val flags = readByte().toInt()
    var remaining = readSynchsafe()
    if (flags and 0x40 != 0) {
        val ext = if (version == 4) readSynchsafe() else readInt().toLong() + 4
        if (ext !in 4..remaining) return null
        skip(ext - 4)
        remaining -= ext
    }
    while (remaining >= 10) {
        val frame = readUtf8(4)
        val size = if (version == 4) readSynchsafe() else readInt().toLong()
        skip(2)
        if (size !in 1..remaining - 10 || size > MAX_ART + 65536) return null
        if (frame == "APIC") {
            val picture = Buffer().write(readByteArray(size))
            val enc = picture.readByte().toInt()
            val mimeEnd = picture.indexOf(0)
            if (mimeEnd < 0) return null
            picture.skip(mimeEnd + 2)
            if (enc == 1 || enc == 2) {
                while (picture.readShort().toInt() != 0) Unit
            } else {
                val end = picture.indexOf(0)
                if (end < 0) return null
                picture.skip(end + 1)
            }
            return if (picture.size in 1..MAX_ART) picture.readByteArray() else null
        }
        skip(size)
        remaining -= 10 + size
    }
    return null
}

private fun BufferedSource.readSynchsafe(): Long {
    var length = 0L
    repeat(4) { length = (length shl 7) or (readByte().toLong() and 127) }
    return length
}
