package dev.mochiplay.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import dev.mochiplay.i18n.*
import dev.mochiplay.provider.AudioFormat
import dev.mochiplay.provider.Kind
import dev.mochiplay.provider.PlayRequest
import dev.mochiplay.provider.PlayTarget
import dev.mochiplay.provider.PlaybackSession
import dev.mochiplay.provider.PlaybackState
import dev.mochiplay.provider.Quality
import dev.mochiplay.provider.Transport
import java.io.File
import java.io.FileNotFoundException
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.openani.mediamp.MediaStatus
import org.openani.mediamp.PlaybackErrorCode
import org.openani.mediamp.PlaybackEvent
import org.openani.mediamp.PlaybackException
import org.openani.mediamp.features.AudioLevelController
import org.openani.mediamp.mpv.MPVHandle
import org.openani.mediamp.mpv.MpvMediampPlayer
import org.openani.mediamp.mpv.compose.MpvMediampPlayerSurface
import org.openani.mediamp.source.UriMediaData
import okio.Path.Companion.toOkioPath

/** All transport commands and publication run on the Swing event dispatch thread. */
internal class DesktopDeck(private val scope: CoroutineScope) : PlaybackSession {
    private val current = MutableStateFlow(PlaybackState())
    override val state = current.asStateFlow()
    override var onTransport: (Transport) -> Unit = {}
    private var playback: Job? = null
    private var playWhenReady = false
    private var player by mutableStateOf<MpvMediampPlayer?>(null)

    // Extract and load the native runtime off the EDT, once, even when the first request is replaced.
    private val engine = scope.async(Dispatchers.IO, start = CoroutineStart.LAZY) {
        MpvMediampPlayer(Unit, scope.coroutineContext, Dispatchers.Main.immediate) { mpv ->
            mpv.option("audio-client-name", text(Res.string.desktop_app_name))
            mpv.option("audio-display", "no")
            mpv.option("sub-auto", "no")
            mpv.option("audio-file-auto", "no")
        }
    }

    @Composable
    fun Video(modifier: Modifier) {
        player?.let { MpvMediampPlayerSurface(it, modifier) }
    }

    override fun load(request: PlayRequest) = dispatch {
        playback?.cancel()
        player?.stopPlayback()
        val track = request.track
        playWhenReady = request.autoplay
        current.value = PlaybackState(
            ref = track.ref,
            positionMs = if (track.live) 0 else request.startMs.coerceAtLeast(0),
            durationMs = if (track.live) 0 else track.durationMs,
            buffering = true,
            volume = current.value.volume,
        )
        playback = scope.launch {
            try {
                val target = request.target as? PlayTarget.File
                val uriText = target?.uri
                val isFile = uriText != null && uriText.startsWith("file:", ignoreCase = true)
                val isLoopback = uriText != null && isLoopbackHttpUri(uriText)
                if (target == null || (!isFile && !isLoopback)) {
                    fail(text(Res.string.desktop_source_error))
                    return@launch
                }
                val file = if (isFile) File(URI(uriText)) else null
                engine.start()
                val source = if (file != null) {
                    withContext(Dispatchers.IO) {
                        if (!file.isFile || !file.canRead()) throw FileNotFoundException()
                        if (track.ref.provider == "local") track.variants.firstOrNull()?.format else file.sourceInfo()
                    }
                } else {
                    request.variant?.format
                }
                val backend = engine.await()
                player = backend
                backend.features.getOrFail(AudioLevelController).setVolume(current.value.volume)
                playMedia(backend, file?.absolutePath ?: uriText, request, source)
            } catch (e: CancellationException) {
                throw e
            } catch (e: PlaybackException) {
                fail(e.description())
            } catch (_: FileNotFoundException) {
                fail(text(Res.string.desktop_file_unavailable))
            } catch (_: LinkageError) {
                fail(text(Res.string.desktop_runtime_missing))
            } catch (e: Exception) {
                System.err.println("DesktopPlayback failed to open ${request.track.ref.provider}:${request.track.id}: ${e::class.simpleName}: ${e.message}")
                fail(text(Res.string.desktop_open_failed))
            }
        }
    }

    private fun isLoopbackHttpUri(raw: String): Boolean = runCatching {
        val uri = URI(raw)
        uri.scheme.equals("http", ignoreCase = true) &&
            (uri.host == "127.0.0.1" || uri.host.equals("localhost", ignoreCase = true) || uri.host == "::1" || uri.host == "[::1]")
    }.getOrDefault(false)

    private suspend fun playMedia(backend: MpvMediampPlayer, mediaUri: String, request: PlayRequest, source: AudioFormat?) = coroutineScope {
        // Identity distinguishes two consecutive queue entries that reference the same recording.
        val data = UriMediaData(mediaUri)
        launch(start = CoroutineStart.UNDISPATCHED) {
            backend.events.collect { event ->
                if (event is PlaybackEvent.MediaEnded && event.mediaData === data) {
                    publish(current.value.copy(
                        playing = false, ended = true, buffering = false, positionMs = event.finalPositionMillis,
                    ))
                    onTransport(Transport.ENDED)
                }
            }
        }
        backend.setMediaData(data, playWhenReady, current.value.positionMs)
        val mpv = backend.impl as MPVHandle
        launch {
            // The output device can change while the track remains open. No clock is synthesized here.
            while (isActive && backend.mediaData.value === data) {
                val stream = mpv.streamFormat(source, request.variant?.format)
                publish(current.value.copy(format = stream, output = mpv.outputFormat(), route = mpv.route()))
                delay(1000)
            }
        }
        combine(backend.state, backend.currentPositionMillis, backend.mediaProperties) { status, position, media ->
            val error = (status.mediaStatus as? MediaStatus.Error)?.error
            current.value.copy(
                positionMs = position,
                durationMs = if (request.track.live) 0 else media?.durationMillis ?: request.track.durationMs,
                playing = status.isPlaying,
                buffering = status.isBuffering,
                ended = status.mediaStatus == MediaStatus.Ended,
                error = error?.description(),
            )
        }.collect(::publish)
    }

    override fun play() = dispatch {
        playWhenReady = true
        player?.play()
    }

    override fun pause() = dispatch {
        playWhenReady = false
        player?.pause()
    }

    override fun seek(positionMs: Long) = dispatch {
        val state = current.value
        val ref = state.ref ?: return@dispatch
        if (ref.kind == Kind.STATION) return@dispatch
        val target = positionMs.coerceIn(0L, state.durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE)
        publish(state.copy(positionMs = target, ended = false))
        player?.seekTo(target)
    }

    override fun volume(value: Float) = dispatch {
        val volume = value.coerceIn(0f, 1f)
        player?.features?.getOrFail(AudioLevelController)?.setVolume(volume)
        publish(current.value.copy(volume = volume))
    }

    override fun stop() = dispatch { clear() }

    override fun release() = dispatch {
        clear()
        // The opening request may have been cancelled before it attached the native handle.
        if (!engine.isActive && !engine.isCompleted) engine.cancel()
        else if (!engine.isCancelled) scope.launch { engine.await().close() }
        player = null
        onTransport = {}
    }

    private fun clear() {
        playback?.cancel()
        playback = null
        player?.stopPlayback()
        current.value = PlaybackState(volume = current.value.volume)
    }

    private fun fail(message: String) {
        player?.stopPlayback()
        current.value = PlaybackState(ref = current.value.ref, error = message, volume = current.value.volume)
    }

    private fun dispatch(block: () -> Unit) {
        if (javax.swing.SwingUtilities.isEventDispatchThread()) block() else scope.launch { block() }
    }

    private fun publish(state: PlaybackState) {
        current.value = state
    }
}

internal fun localAudioPath(uri: String) = if (uri.startsWith("file:", ignoreCase = true)) File(URI(uri)).toOkioPath() else null

private fun PlaybackException.description(): String = when (code) {
    PlaybackErrorCode.ACCESS_DENIED -> text(Res.string.desktop_access_denied)
    PlaybackErrorCode.IO -> text(Res.string.desktop_file_unavailable)
    PlaybackErrorCode.UNSUPPORTED_FORMAT -> text(Res.string.desktop_unsupported_format)
    PlaybackErrorCode.DECODING -> text(Res.string.desktop_decode_failed)
    PlaybackErrorCode.INTERNAL -> text(Res.string.desktop_play_failed)
}

private fun MPVHandle.positive(key: String): Int? = getPropertyLongOrNull(key)?.toInt()?.takeIf { it > 0 }

private fun MPVHandle.streamFormat(source: AudioFormat?, selected: AudioFormat?): AudioFormat? {
    val codec = getPropertyString("audio-codec-name") ?: getPropertyString("current-tracks/audio/codec") ?: return null
    val hz = positive("audio-params/samplerate") ?: positive("current-tracks/audio/demux-samplerate")
    val count = positive("audio-params/channel-count") ?: positive("current-tracks/audio/demux-channel-count")
    val lossless = codec in setOf("flac", "alac", "ape", "truehd") || codec.startsWith("pcm_")
    val quality = when {
        lossless -> losslessQuality(hz)
        selected?.quality == Quality.EFFICIENT -> Quality.EFFICIENT
        selected?.quality == Quality.HIGH -> Quality.HIGH
        else -> null
    }
    return AudioFormat(
        quality = quality,
        codec = if (codec.startsWith("pcm_")) "PCM" else codec.uppercase(),
        sampleRate = hz,
        bitDepth = source?.bitDepth?.takeIf { lossless },
        bitrate = positive("current-tracks/audio/demux-bitrate") ?: source?.bitrate ?: positive("audio-bitrate"),
        channels = count,
        spatial = spatialLayout(count),
        digitalMaster = selected?.digitalMaster,
    )
}

private fun MPVHandle.outputFormat(): AudioFormat? {
    val hz = positive("audio-out-params/samplerate") ?: return null
    val count = positive("audio-out-params/channel-count")
    val depth = when (getPropertyString("audio-out-params/format")?.removeSuffix("p")) {
        "s16" -> 16
        "s24" -> 24
        "s32", "float" -> 32
        "double" -> 64
        else -> null
    }
    return AudioFormat(codec = "PCM", sampleRate = hz, bitDepth = depth, channels = count, spatial = spatialLayout(count))
}

private fun MPVHandle.route(): String? {
    val device = getPropertyString("audio-device")?.takeUnless { it == "auto" }
    return device ?: getPropertyString("current-ao")?.let { text(Res.string.desktop_default_output, it.uppercase()) }
}
