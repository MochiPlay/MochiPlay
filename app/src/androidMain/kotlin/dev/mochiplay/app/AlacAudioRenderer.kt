package dev.mochiplay.app

import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.decoder.CryptoConfig
import androidx.media3.decoder.DecoderException
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.decoder.SimpleDecoder
import androidx.media3.decoder.SimpleDecoderOutputBuffer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DecoderAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import dev.mochiplay.applemusic.mp4.AlacDecoder
import dev.mochiplay.applemusic.mp4.AlacParams
import dev.mochiplay.applemusic.mp4.parseAlacMagicCookie

@OptIn(UnstableApi::class)
internal class AlacAudioRenderer(
    handler: Handler,
    listener: AudioRendererEventListener,
    sink: AudioSink,
    private val selector: MediaCodecSelector,
    private val onInput: (Format) -> Unit
) : DecoderAudioRenderer<AlacPacketDecoder>(handler, listener, sink) {
    override fun getName() = "AlacAudioRenderer"

    override fun supportsFormatInternal(format: Format): Int {
        if (format.sampleMimeType != MimeTypes.AUDIO_ALAC) return C.FORMAT_UNSUPPORTED_TYPE
        if (format.cryptoType != C.CRYPTO_TYPE_NONE) return C.FORMAT_UNSUPPORTED_DRM
        val params = format.alacParams() ?: return C.FORMAT_UNSUPPORTED_SUBTYPE
        val preferred = selector.getDecoderInfos(MimeTypes.AUDIO_ALAC, false, false).firstOrNull()
        if (preferred != null && preferred.name != "c2.qti.alac.sw.decoder") return C.FORMAT_UNSUPPORTED_SUBTYPE
        return if (sinkSupportsFormat(params.outputFormat())) C.FORMAT_HANDLED else C.FORMAT_UNSUPPORTED_SUBTYPE
    }

    override fun createDecoder(format: Format, cryptoConfig: CryptoConfig?): AlacPacketDecoder {
        val params = format.alacParams() ?: throw DecoderException("Invalid ALAC configuration")
        return AlacPacketDecoder(format, params)
    }

    override fun getOutputFormat(decoder: AlacPacketDecoder): Format {
        onInput(decoder.input)
        return decoder.output
    }

    private fun Format.alacParams(): AlacParams? {
        val cookie = initializationData.firstOrNull() ?: return null
        return try {
            // Multichannel ALAC requires a separate coded-to-speaker channel map.
            parseAlacMagicCookie(cookie).takeIf { it.channels <= 2 && it.sampleSize in setOf(16, 24, 32) }
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}

@OptIn(UnstableApi::class)
private fun AlacParams.outputFormat() = Util.getPcmFormat(Util.getPcmEncoding(sampleSize), channels, sampleRate)

@OptIn(UnstableApi::class)
internal class AlacPacketDecoder(val input: Format, params: AlacParams) :
    SimpleDecoder<DecoderInputBuffer, SimpleDecoderOutputBuffer, DecoderException>(arrayOfNulls(8), arrayOfNulls(8)) {
    private val decoder = AlacDecoder(params)
    val output = params.outputFormat()

    override fun getName() = "MochiALAC"
    override fun createInputBuffer() = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL)
    override fun createOutputBuffer() = SimpleDecoderOutputBuffer(::releaseOutputBuffer)
    override fun createUnexpectedDecodeException(error: Throwable) = DecoderException("ALAC decode failed", error)

    override fun decode(input: DecoderInputBuffer, output: SimpleDecoderOutputBuffer, reset: Boolean): DecoderException? {
        val data = input.data ?: return DecoderException("Missing ALAC packet")
        val pcm = decoder.decodePacket(ByteArray(data.remaining()).also { data.get(it) })
        val bytes = decoder.params.sampleSize / 8
        val buffer = output.init(input.timeUs, pcm.sampleCount * pcm.channels.size * bytes)
        for (i in 0 until pcm.sampleCount) {
            for (plane in pcm.channels) {
                val sample = plane[i]
                buffer.putShort(sample.toShort())
                if (bytes >= 3) buffer.put((sample shr 16).toByte())
                if (bytes == 4) buffer.put((sample shr 24).toByte())
            }
        }
        buffer.flip()
        return null
    }
}
