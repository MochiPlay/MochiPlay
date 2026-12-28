package dev.mochiplay.app

import android.content.Context
import android.media.MediaFormat
import android.os.Build
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import dev.mochiplay.provider.AudioFormat
import dev.mochiplay.provider.OutputMode

/** One per player. A retiring crossfade deck cannot publish its PCM or USB route on the new deck. */
@OptIn(UnstableApi::class)
internal class PlaybackRenderers(
    context: Context,
    val mode: OutputMode,
    attributes: AudioAttributes,
    source: AudioFormat?,
    onLost: (PlaybackRenderers) -> Unit
) : DefaultRenderersFactory(context) {
    private val usb = if (mode == OutputMode.EXCLUSIVE && Build.VERSION.SDK_INT >= 34) {
        UsbAudioSink(context, attributes, source) { onLost(this) }
    } else null
    val verifiedRoute get() = if (Build.VERSION.SDK_INT >= 34) usb?.verifiedRoute else null
    @Volatile var decoded: Format? = null
        private set

    init { setEnableAudioFloatOutput(mode == OutputMode.HIFI) }

    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean,
        enableAudioOutputPlaybackParams: Boolean): AudioSink {
        val delegate = if (mode == OutputMode.EXCLUSIVE) checkNotNull(usb) else checkNotNull(
            super.buildAudioSink(context, enableFloatOutput, enableAudioOutputPlaybackParams))
        return object : ForwardingAudioSink(delegate) {
            override fun configure(config: AudioSink.AudioSinkConfig) {
                super.configure(config)
                // Before DefaultAudioSink can convert integer PCM to float or reduce it to 16-bit.
                decoded = config.format.takeIf { it.sampleMimeType == MimeTypes.AUDIO_RAW }
            }

            override fun reset() {
                decoded = null
                super.reset()
            }
        }
    }

    override fun buildAudioRenderers(context: Context, extensionRendererMode: Int, mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean, audioSink: AudioSink, eventHandler: Handler,
        eventListener: AudioRendererEventListener, out: ArrayList<Renderer>) {
        // Prefer our packet decoder over the QTI codec, which can return a buffer before
        // MediaCodecRenderer has an output format. Keep the original media source and seek map.
        out.add(AlacAudioRenderer(eventHandler, eventListener, audioSink, mediaCodecSelector) { input ->
            if (Build.VERSION.SDK_INT >= 34) usb?.inputFormat = input
        })
        if (usb == null || Build.VERSION.SDK_INT < 34) {
            return super.buildAudioRenderers(context, extensionRendererMode, mediaCodecSelector,
                enableDecoderFallback, audioSink, eventHandler, eventListener, out)
        }
        // Keep source and decoded formats paired synchronously; analytics callbacks arrive too late.
        // No platform loudness controller for exclusive audio.
        out.add(object : MediaCodecAudioRenderer(context, codecAdapterFactory, mediaCodecSelector,
            enableDecoderFallback, eventHandler, eventListener, audioSink, null) {
            override fun getMediaFormat(format: Format, codecMimeType: String, codecMaxInputSize: Int,
                codecOperatingRate: Float): MediaFormat {
                val media = super.getMediaFormat(format, codecMimeType, codecMaxInputSize, codecOperatingRate)
                usb.preferredEncoding(format)?.let { media.setInteger(MediaFormat.KEY_PCM_ENCODING, it) }
                return media
            }

            override fun onOutputFormatChanged(format: Format, mediaFormat: MediaFormat?) {
                usb.inputFormat = format
                super.onOutputFormatChanged(format, mediaFormat)
            }
        })
    }
}
