package dev.mochiplay.provider.applemusic

import dev.mochiplay.applemusic.mp4.AlacWavInfo
import dev.mochiplay.applemusic.mp4.writeAlacFragmentsAsWav
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile

private val cachedAlacDecoderSupport: Boolean by lazy {
    val buildClass = try {
        Class.forName("android.os.Build\$VERSION")
    } catch (_: Throwable) {
        // Desktop JVM (mpv decodes ALAC natively in software).
        return@lazy true
    }
    try {
        val listClass = Class.forName("android.media.MediaCodecList")
        val allCodecs = listClass.getField("ALL_CODECS").getInt(null)
        val codecList = listClass.getConstructor(Int::class.javaPrimitiveType).newInstance(allCodecs)
        val codecInfos = listClass.getMethod("getCodecInfos").invoke(codecList) as? Array<*> ?: return@lazy false
        val infoClass = Class.forName("android.media.MediaCodecInfo")
        val isEncoder = infoClass.getMethod("isEncoder")
        val getSupportedTypes = infoClass.getMethod("getSupportedTypes")
        codecInfos.any { info ->
            if (info == null) return@any false
            if (isEncoder.invoke(info) == true) return@any false
            val types = getSupportedTypes.invoke(info) as? Array<*> ?: return@any false
            types.any { it is String && it.equals("audio/alac", ignoreCase = true) }
        }
    } catch (_: Throwable) {
        // Conservative fallback on Android when MediaCodec probing fails.
        @Suppress("UNUSED_VARIABLE") val unused = buildClass
        false
    }
}

/**
 * Reports whether the current runtime has a native ALAC decoder.
 * Desktop JVM uses mpv (always true); Android checks MediaCodecList for `audio/alac`.
 */
internal fun platformHasAlacDecoder(): Boolean = cachedAlacDecoderSupport

/**
 * Decodes clear ALAC fragments directly into a bit-exact RIFF/WAVE file on [dest].
 */
internal fun writeAlacFragmentsToWavFile(
    init: ByteArray,
    fragments: List<ByteArray>,
    dest: File,
): AlacWavInfo {
    var result: AlacWavInfo? = null
    FileOutputStream(dest).use { raw ->
        val buffered = BufferedOutputStream(raw, 64 * 1024)
        result = writeAlacFragmentsAsWav(
            init = init,
            fragments = fragments,
            write = { bytes, len -> buffered.write(bytes, 0, len) },
            patchHeader = { header ->
                buffered.flush()
                raw.fd.sync()
                RandomAccessFile(dest, "rw").use { raf ->
                    raf.seek(0L)
                    raf.write(header)
                    raf.fd.sync()
                }
            },
        )
        buffered.flush()
    }
    return requireNotNull(result)
}
