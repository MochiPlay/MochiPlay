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
import dev.mochiplay.provider.OutputMode
import dev.mochiplay.provider.Transport
import java.io.File
import java.io.FileNotFoundException
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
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

    private var engine: Deferred<MpvMediampPlayer>? = null
    private var engineMode: OutputMode? = null

    // Keep one handle across tracks. Recreate on mode changes because mpv cannot
    // reset an explicit audio-format to automatic via the string option API.
    private fun engineFor(mode: OutputMode): Deferred<MpvMediampPlayer> {
        engine?.let { if (mode == engineMode && !it.isCancelled) return it }
        closeEngine()
        engineMode = mode
        return scope.async(Dispatchers.IO) {
            MpvMediampPlayer(Unit, scope.coroutineContext, Dispatchers.Main.immediate) { mpv ->
                mpv.option("audio-client-name", text(Res.string.desktop_app_name))
                mpv.option("audio-display", "no")
                mpv.option("sub-auto", "no")
                mpv.option("audio-file-auto", "no")
                mode.configureWindowsAudio { key, value ->
                    if (!mpv.option(key, value)) {
                        if (mode == OutputMode.EXCLUSIVE) throw ExclusiveOutputUnavailable()
                        error("mpv option: $key")
                    }
                }
            }
        }.also { engine = it }
    }

    private fun closeEngine() {
        val old = engine ?: return
        engine = null
        engineMode = null
        player = null
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            old.join()
            if (!old.isCancelled) old.await().close()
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
                val engine = engineFor(if (DesktopPlatform.isWindows) request.outputMode else OutputMode.STANDARD)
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
                if (request.outputMode != OutputMode.EXCLUSIVE) {
                    backend.features.getOrFail(AudioLevelController).setVolume(current.value.volume)
                }
                playMedia(backend, file?.absolutePath ?: uriText, request, source)
            } catch (e: CancellationException) {
                throw e
            } catch (_: ExclusiveOutputUnavailable) {
                fail(text(Res.string.output_exclusive_unavailable))
            } catch (e: PlaybackException) {
                fail(e.description(request.outputMode))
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
        val exclusive = request.outputMode == OutputMode.EXCLUSIVE
        launch(start = CoroutineStart.UNDISPATCHED) {
            backend.events.collect { event ->
                if (event is PlaybackEvent.MediaEnded && event.mediaData === data) {
                    publish(current.value.withoutOutput().copy(
                        playing = false, ended = true, buffering = false, positionMs = event.finalPositionMillis,
                    ))
                    if (exclusive) {
                        this@coroutineScope.coroutineContext[Job]?.cancel()
                        backend.stopPlayback() // MediaMP uses keep-open=always, including at EOF.
                    }
                    onTransport(Transport.ENDED)
                }
            }
        }
        backend.setMediaData(data, playWhenReady && !exclusive, current.value.positionMs)
        val mpv = backend.impl as MPVHandle
        val audio = MpvAudio(mpv::getPropertyString)
        if (exclusive) {
            while (true) {
                val error = (backend.state.value.mediaStatus as? MediaStatus.Error)?.error
                if (error != null) throw error
                val sample = audio.exclusiveSample(current.value, source)
                if (sample != null) {
                    publish(sample)
                    break
                }
                delay(20)
            }
            if (playWhenReady) backend.play()
        }
        launch {
            // The device or stream format can change while a track remains open.
            while (isActive && backend.mediaData.value === data) {
                if (exclusive) {
                    delay(100)
                    if (backend.state.value.mediaStatus == MediaStatus.Ended) break
                    audio.exclusiveSample(current.value, source)?.let(::publish)
                } else {
                    publish(audio.sample(current.value, source))
                    delay(1000)
                }
            }
        }
        combine(backend.state, backend.currentPositionMillis, backend.mediaProperties) { status, position, media ->
            val error = (status.mediaStatus as? MediaStatus.Error)?.error
            if (exclusive && error != null) throw error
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
        if (engineMode != OutputMode.EXCLUSIVE) player?.play()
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
        if (engineMode != OutputMode.EXCLUSIVE) player?.features?.getOrFail(AudioLevelController)?.setVolume(volume)
        publish(current.value.copy(volume = volume))
    }

    override fun stop() = dispatch { clear() }

    override fun release() = dispatch {
        clear()
        closeEngine()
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
        current.value = current.value.withoutOutput().copy(playing = false, buffering = false, error = message)
    }

    private fun dispatch(block: () -> Unit) {
        if (javax.swing.SwingUtilities.isEventDispatchThread()) block() else scope.launch { block() }
    }

    private fun publish(state: PlaybackState) {
        current.value = state
    }
}

internal fun localAudioPath(uri: String) = if (uri.startsWith("file:", ignoreCase = true)) File(URI(uri)).toOkioPath() else null

private fun PlaybackException.description(mode: OutputMode = OutputMode.STANDARD): String = when (code) {
    PlaybackErrorCode.ACCESS_DENIED -> text(Res.string.desktop_access_denied)
    PlaybackErrorCode.IO -> text(Res.string.desktop_file_unavailable)
    PlaybackErrorCode.UNSUPPORTED_FORMAT -> text(Res.string.desktop_unsupported_format)
    PlaybackErrorCode.DECODING -> text(Res.string.desktop_decode_failed)
    PlaybackErrorCode.INTERNAL -> if (mode == OutputMode.EXCLUSIVE) text(Res.string.output_exclusive_unavailable) else text(Res.string.desktop_play_failed)
}
