package dev.mochiplay.provider.applemusic

import dev.mochiplay.applemusic.internal.platform.AmFile
import dev.mochiplay.applemusic.internal.platform.AmFileOutputStream
import dev.mochiplay.applemusic.internal.platform.AmRandomAccessFile
import dev.mochiplay.applemusic.internal.platform.use

import dev.mochiplay.applemusic.mp4.AlacWavInfo
import dev.mochiplay.applemusic.mp4.writeAlacFragmentsAsWav

internal expect fun amPlatformSupportsAlacDecoder(): Boolean

private val cachedAlacDecoderSupport: Boolean by lazy { amPlatformSupportsAlacDecoder() }

/**
 * Reports whether the current runtime has a native ALAC decoder.
 * Desktop JVM uses mpv (always true); Android checks MediaCodecList for `audio/alac`.
 */
internal fun platformHasAlacDecoder(): Boolean = cachedAlacDecoderSupport

/**
 * Decodes clear ALAC fragments directly into a bit-exact RIFF/WAVE file on [dest].
 */
internal fun writeAlacFragmentsToWavAmFile(
    init: ByteArray,
    fragments: List<ByteArray>,
    dest: AmFile,
): AlacWavInfo {
    var result: AlacWavInfo? = null
    AmFileOutputStream(dest).use { raw ->
        val buffered = raw
        result = writeAlacFragmentsAsWav(
            init = init,
            fragments = fragments,
            write = { bytes, len -> buffered.write(bytes, 0, len) },
            patchHeader = { header ->
                buffered.flush()
                raw.sync()
                AmRandomAccessFile(dest, "rw").use { raf ->
                    raf.seek(0L)
                    raf.write(header)
                    raf.flush()
                }
            },
        )
        buffered.flush()
    }
    return requireNotNull(result)
}
