package dev.mochiplay.app

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioMixerAttributes
import android.media.AudioRouting
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.annotation.RequiresApi
import androidx.media3.common.AudioAttributes
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.AudioTrackAudioOutput
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import dev.mochiplay.provider.AudioFormat
import java.nio.ByteBuffer

/** Keep decoder PCM intact: DefaultAudioSink would convert packed 24/32-bit PCM to float or 16-bit.
 * Media3 still owns the AudioTrack builder, buffer sizing, non-blocking writes and position tracker.
 * All device callbacks run on the renderer looper, never concurrently with a write or release. */
@RequiresApi(34)
@OptIn(UnstableApi::class)
internal class UsbAudioSink(
    context: Context,
    private val attributes: AudioAttributes,
    private val rendition: AudioFormat?,
    private val onLost: () -> Unit
) : AudioSink {
    private val manager = context.getSystemService(AudioManager::class.java)
    private val media = attributes.platformAudioAttributes
    private val provider = AudioTrackAudioOutputProvider.Builder(context).build()
    private lateinit var listener: AudioSink.Listener
    private lateinit var format: Format
    private var sessionId = C.AUDIO_SESSION_ID_UNSET
    private var active: Connection? = null
    private var playing = false
    private var pendingBuffer = false
    private var failed = false
    private var draining = false
    private var startUs = AudioSink.CURRENT_POSITION_NOT_SET
    private var writtenBytes = 0L
    private var discontinuity = false
    @Volatile var verifiedRoute: String? = null
        private set

    var inputFormat: Format? = null

    // Media3 probes 16-bit support even to select a high-resolution decoder. This reports the
    // sink's accepted input types. Actual USB availability is mandatory at configure and open.
    override fun supportsFormat(format: Format) = getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED

    override fun getFormatSupport(format: Format): Int {
        if (format.sampleMimeType != MimeTypes.AUDIO_RAW) return AudioSink.SINK_FORMAT_UNSUPPORTED
        return when (format.pcmEncoding) {
            C.ENCODING_PCM_16BIT, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT ->
                AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
            else -> AudioSink.SINK_FORMAT_UNSUPPORTED
        }
    }

    // Prefer the source integer width, even on DACs that also expose float. The codec may ignore
    // KEY_PCM_ENCODING; configure() checks its actual output before any samples can be queued.
    fun preferredEncoding(input: Format): Int? {
        if (input.sampleMimeType == MimeTypes.AUDIO_RAW) return input.pcmEncoding
        val bits = maxOf(pcmBits(input.pcmEncoding) ?: 0, rendition?.bitDepth ?: 0)
        val integer = Util.getPcmEncoding(bits.coerceAtLeast(16))
        val pcm = Util.getPcmFormat(integer, input.channelCount, input.sampleRate)
        return if (runCatching { match(pcm) }.getOrNull() != null) integer else null
    }

    private fun preservesInput(pcm: Format): Boolean {
        val input = inputFormat ?: return false
        if (input.sampleRate > 0 && input.sampleRate != pcm.sampleRate ||
            input.channelCount > 0 && input.channelCount != pcm.channelCount ||
            input.channelMask > 0 && input.channelMask != Util.getAudioTrackChannelConfig(pcm)) return false
        val sourceBits = maxOf(pcmBits(input.pcmEncoding) ?: 0, rendition?.bitDepth ?: 0)
        val precision = if (pcm.pcmEncoding == C.ENCODING_PCM_FLOAT) 24 else pcmBits(pcm.pcmEncoding) ?: return false
        if (input.sampleMimeType == MimeTypes.AUDIO_RAW && input.pcmEncoding != pcm.pcmEncoding) return false
        val floatInput = input.pcmEncoding == C.ENCODING_PCM_FLOAT
        return (floatInput && pcm.pcmEncoding == input.pcmEncoding || precision >= sourceBits) &&
            (rendition?.sampleRate == null || rendition.sampleRate == pcm.sampleRate) &&
            (rendition?.channels == null || rendition.channels == pcm.channelCount)
    }

    private fun match(pcm: Format): Pair<AudioDeviceInfo, AudioMixerAttributes>? {
        val device = manager?.getAudioDevicesForAttributes(media)?.singleOrNull() ?: return null
        if (!device.isSink || device.type != AudioDeviceInfo.TYPE_USB_DEVICE &&
            device.type != AudioDeviceInfo.TYPE_USB_HEADSET && device.type != AudioDeviceInfo.TYPE_USB_ACCESSORY) return null
        val mask = Util.getAudioTrackChannelConfig(pcm)
        if (mask == 0 || Integer.bitCount(mask) != pcm.channelCount) return null
        val mixer = manager.getSupportedMixerAttributes(device).firstOrNull {
            it.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT &&
                it.format.encoding == pcm.pcmEncoding && it.format.sampleRate == pcm.sampleRate &&
                it.format.channelMask == mask
        } ?: return null
        return device to mixer
    }

    override fun configure(config: AudioSink.AudioSinkConfig) {
        val pcm = config.format
        if (!supportsFormat(pcm) || !preservesInput(pcm) || config.outputChannelMapping != null ||
            runCatching { match(pcm) }.getOrNull() == null) {
            throw AudioSink.ConfigurationException("USB BIT_PERFECT unavailable", pcm)
        }
        if (active != null && (pcm.pcmEncoding != format.pcmEncoding || pcm.sampleRate != format.sampleRate ||
                Util.getAudioTrackChannelConfig(pcm) != Util.getAudioTrackChannelConfig(format))) {
            throw AudioSink.ConfigurationException("USB PCM format changed during playback", pcm)
        }
        format = pcm
    }

    private inner class Connection(val device: AudioDeviceInfo, val mixer: AudioMixerAttributes) : AudioDeviceCallback() {
        private val audio = checkNotNull(manager)
        private val handler = Handler(checkNotNull(Looper.myLooper()))
        private var claimed = false
        private var output: AudioTrackAudioOutput? = null
        private var config: AudioSink.AudioTrackConfig? = null
        private var routeDeadline = 0L
        val positionUs get() = output?.positionUs ?: 0L
        val bufferUs get() = Util.sampleCountToDurationUs(output?.bufferSizeInFrames ?: 0L, format.sampleRate)
        private val routing = AudioRouting.OnRoutingChangedListener { checkConnection() }
        private val preference = AudioManager.OnPreferredMixerAttributesChangedListener { _, changed, _ ->
            if (changed.id == device.id) checkConnection()
        }

        fun open() {
            val target = provider.getOutputConfig(AudioOutputProvider.FormatConfig.Builder(format)
                .setAudioAttributes(attributes).setAudioSessionId(sessionId).setPreferredDevice(device).build())
            check(!target.isOffload && !target.isTunneling && target.encoding == mixer.format.encoding &&
                target.sampleRate == mixer.format.sampleRate && target.channelMask == mixer.format.channelMask)
            check(audio.setPreferredMixerAttributes(media, device, mixer))
            claimed = true
            val created = provider.getAudioOutput(target)
            output = created
            val track = created.audioTrack
            check(track.setPreferredDevice(device) && track.format == mixer.format)
            audio.registerAudioDeviceCallback(this, handler)
            audio.addOnPreferredMixerAttributesChangedListener({ handler.post(it) }, preference)
            track.addOnRoutingChangedListener(routing, handler)
            config = AudioSink.AudioTrackConfig(track.audioFormat, track.sampleRate, track.channelConfiguration,
                false, false, target.bufferSize).also { listener.onAudioTrackInitialized(it) }
            listener.onAudioSessionIdChanged(track.audioSessionId)
            start()
        }

        private fun preferred() = audio.getPreferredMixerAttributes(media, device) == mixer &&
            audio.getAudioDevicesForAttributes(media).singleOrNull()?.id == device.id

        fun start() {
            check(preferred())
            routeDeadline = SystemClock.elapsedRealtime() + 750
            checkNotNull(output).play()
            verifyRoute()
        }

        // Android exposes the actual route only after play(). Never prime an unknown route with music.
        private fun verifyRoute(): Boolean {
            val track = checkNotNull(output).audioTrack
            val route = if (Build.VERSION.SDK_INT >= 36) {
                track.routedDevices.also { check(it.size <= 1) }.singleOrNull()
            } else track.routedDevice
            if (route == null && verifiedRoute == null && SystemClock.elapsedRealtime() < routeDeadline) return false
            check(route?.id == device.id && track.format == mixer.format && preferred())
            verifiedRoute = device.productName.toString().ifBlank { "USB" }
            return true
        }

        private fun checkConnection() {
            if (active !== this || failed) return
            runCatching { if (playing && !draining) verifyRoute() else check(preferred()) }.onFailure { fail() }
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            if (active === this && removedDevices.any { it.id == device.id }) fail()
        }

        fun write(buffer: ByteBuffer, count: Int, timeUs: Long): Boolean {
            if (verifiedRoute == null && !verifyRoute()) return false
            return checkNotNull(output).write(buffer, count, timeUs)
        }

        fun pause() {
            verifiedRoute = null
            output?.pause()
        }

        fun drain() {
            verifiedRoute = null
            output?.stop()
        }

        fun close() {
            verifiedRoute = null
            runCatching { output?.audioTrack?.removeOnRoutingChangedListener(routing) }
            runCatching { audio.unregisterAudioDeviceCallback(this) }
            runCatching { audio.removeOnPreferredMixerAttributesChangedListener(preference) }
            try {
                output?.release()
            } finally {
                if (claimed) runCatching {
                    if (audio.getPreferredMixerAttributes(media, device) == mixer) {
                        check(audio.clearPreferredMixerAttributes(media, device))
                    }
                }.onFailure { android.util.Log.w("UsbAudioSink", "Could not clear USB mixer preference", it) }
                config?.let { listener.onAudioTrackReleased(it) }
            }
        }
    }

    private fun fail() {
        if (failed) return
        failed = true
        closeConnection()
        onLost()
    }

    private fun closeConnection() {
        val old = active
        active = null
        old?.close()
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        if (!buffer.hasRemaining()) return true
        if (failed) throw AudioSink.WriteException(AudioTrack.ERROR_INVALID_OPERATION, format, false)
        // Hold Media3's buffer for retry so the renderer can become ready without starting a paused track.
        pendingBuffer = true
        if (!playing) return false
        val connection = active ?: try {
            val (device, mixer) = checkNotNull(match(format))
            Connection(device, mixer).also { active = it; it.open() }
        } catch (e: Exception) {
            closeConnection()
            throw AudioSink.InitializationException("USB BIT_PERFECT unavailable", AudioTrack.STATE_UNINITIALIZED,
                format, false, e)
        }
        if (startUs == AudioSink.CURRENT_POSITION_NOT_SET || discontinuity) {
            startUs = presentationTimeUs - writtenUs()
            if (discontinuity) listener.onPositionDiscontinuity()
            discontinuity = false
        }
        val before = buffer.remaining()
        try {
            pendingBuffer = !connection.write(buffer, encodedAccessUnitCount, presentationTimeUs)
        } catch (e: Exception) {
            closeConnection()
            val code = (e as? AudioOutput.WriteException)?.errorCode ?: AudioTrack.ERROR_INVALID_OPERATION
            throw AudioSink.WriteException(code, format, false)
        }
        writtenBytes += before - buffer.remaining()
        return !pendingBuffer
    }

    private fun writtenUs() = Util.sampleCountToDurationUs(
        writtenBytes / Util.getPcmFrameSize(format.pcmEncoding, format.channelCount), format.sampleRate)

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        if (startUs == AudioSink.CURRENT_POSITION_NOT_SET) return startUs
        val duration = writtenUs()
        return startUs + minOf(active?.positionUs ?: duration, duration)
    }

    override fun hasPendingData() = pendingBuffer || (active?.let { it.positionUs < writtenUs() } == true)
    override fun getAudioTrackBufferSizeUs() = active?.bufferUs ?: C.TIME_UNSET
    override fun handleDiscontinuity() { discontinuity = true }

    override fun playToEndOfStream() {
        if (draining) return
        draining = true
        active?.drain()
    }

    override fun isEnded(): Boolean {
        if (!draining || hasPendingData()) return false
        closeConnection()
        return true
    }

    override fun play() {
        playing = true
        if (!draining) runCatching { active?.start() }.onFailure { fail() }
    }

    override fun pause() {
        playing = false
        active?.pause()
    }

    override fun flush() {
        closeConnection()
        startUs = AudioSink.CURRENT_POSITION_NOT_SET
        writtenBytes = 0
        pendingBuffer = false
        discontinuity = false
        draining = false
    }

    override fun reset() { flush(); playing = false }
    override fun release() { reset(); provider.release() }
    override fun setListener(listener: AudioSink.Listener) { this.listener = listener }
    override fun setAudioSessionId(audioSessionId: Int) { sessionId = audioSessionId }
    override fun getAudioAttributes() = attributes
    override fun setAudioAttributes(audioAttributes: AudioAttributes) { if (audioAttributes != attributes) fail() }
    override fun setVolume(volume: Float) { if (volume != 1f) fail() }
    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
        if (playbackParameters != PlaybackParameters.DEFAULT) fail()
    }
    override fun getPlaybackParameters(): PlaybackParameters = PlaybackParameters.DEFAULT
    override fun setSkipSilenceEnabled(skipSilenceEnabled: Boolean) { if (skipSilenceEnabled) fail() }
    override fun getSkipSilenceEnabled() = false
    override fun setAuxEffectInfo(auxEffectInfo: AuxEffectInfo) { if (auxEffectInfo.effectId != AuxEffectInfo.NO_AUX_EFFECT_ID) fail() }
    override fun enableTunnelingV21() = fail()
    override fun disableTunneling() = Unit
}
