package dev.mochiplay.app

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.media.MediaRouter2
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.annotation.RequiresApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import dev.mochiplay.i18n.*
import dev.mochiplay.provider.AudioFormat
import dev.mochiplay.provider.OutputMode
import dev.mochiplay.provider.PlayRequest
import dev.mochiplay.provider.PlayTarget
import dev.mochiplay.provider.PlaybackState
import dev.mochiplay.provider.Transport
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Service-owned ExoPlayer, with a process-owned transport so Activity replacement never interrupts music. */
@OptIn(UnstableApi::class)
internal class AndroidPlayback(private val context: Context) : CrossfadePlayback, Player.Listener {
    private val service = Intent(context, MochiPlaybackService::class.java)
        .setAction(MochiPlaybackService.ACTION_PLAY_REQUEST)
    private val main = Handler(Looper.getMainLooper())
    private val snapshot = MutableStateFlow(PlaybackState())
    override val state = snapshot.asStateFlow()
    private val fading = MutableStateFlow<dev.mochiplay.provider.MediaRef?>(null)
    override val outgoingRef = fading.asStateFlow()
    override var onTransport: (Transport) -> Unit = {}
    var exo by mutableStateOf<ExoPlayer?>(null)
        private set
    private var request: PlayRequest? = null
    internal val hasPlayRequest get() = request != null
    internal var awaitingServiceStart = false
        private set
    private var serial = 0L
    private var renderers: PlaybackRenderers? = null
    private var audioTrack: AudioSink.AudioTrackConfig? = null
    private var routes: Routes? = null
    private var replacePlayer: ((ExoPlayer) -> Unit)? = null
    private var transition: Transition? = null
    internal val transitionVolume: Float? get() = if (transition == null) null else state.value.volume

    private val mixer = object : AnalyticsListener {
        override fun onAudioTrackInitialized(eventTime: AnalyticsListener.EventTime, audioTrackConfig: AudioSink.AudioTrackConfig) {
            audioTrack = audioTrackConfig
            exo?.let(::publish)
        }
        override fun onAudioTrackReleased(eventTime: AnalyticsListener.EventTime, audioTrackConfig: AudioSink.AudioTrackConfig) {
            if (audioTrack === audioTrackConfig) {
                audioTrack = null
                exo?.let(::publish)
            }
        }
    }
    private val clock = object : Runnable {
        override fun run() {
            val player = exo ?: return
            publish(player)
            if (player === exo && player.isPlaying) main.postDelayed(this, 150)
        }
    }

    internal fun createPlayer(mode: OutputMode = request?.outputMode ?: OutputMode.HIFI): ExoPlayer {
        val attributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
        val source = request?.let { it.confirmedFormat() ?: it.variant?.format }
        val renderers = PlaybackRenderers(context, mode, attributes, source) { failed ->
            main.post { if (this.renderers === failed && request != null) failExclusive() }
        }
        val player = ExoPlayer.Builder(context, renderers)
            .setAudioAttributes(attributes, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        this.renderers = renderers
        return player
    }

    private fun failExclusive() {
        serial++ // Ignore events from the stopped track, including late route notifications.
        main.removeCallbacks(clock)
        audioTrack = null
        exo?.stop()
        exo?.clearMediaItems()
        snapshot.value = state.value.copy(playing = false, buffering = false, route = null, output = null,
            outputBackend = null, outputExclusive = null, outputFloat = null,
            decoded = null, decodedFloat = null,
            error = text(Res.string.output_exclusive_unavailable))
    }

    private fun PlayRequest.confirmedFormat(): AudioFormat? {
        val file = target as? PlayTarget.File ?: return null
        return file.streamFormat ?: track.variants.singleOrNull()?.format?.takeIf { file.uri.startsWith("content:") }
    }

    private fun PlayRequest.streamInfo(player: ExoPlayer): AudioFormat? {
        val confirmed = confirmedFormat()
        val input = player.audioFormat ?: return confirmed
        // A provider can serve decoded ALAC through a WAV endpoint. Never override an actual AAC stream.
        if ((input.sampleMimeType == MimeTypes.AUDIO_RAW || input.sampleMimeType == MimeTypes.AUDIO_WAV) &&
            (target as? PlayTarget.File)?.streamFormat?.codec == "ALAC") return confirmed
        return input.streamInfo(confirmed ?: variant?.format)
    }

    private fun observe(player: ExoPlayer) {
        exo = player
        player.addListener(this)
        player.addAnalyticsListener(mixer)
    }

    internal fun attach(player: ExoPlayer, replace: (ExoPlayer) -> Unit) {
        awaitingServiceStart = false
        replacePlayer = replace
        player.volume = state.value.volume
        observe(player)
        if (Build.VERSION.SDK_INT >= 30) routes = Routes(context) { exo?.let(::publish) }
        request?.let { prepare(player, it) }
    }

    internal fun detach(player: ExoPlayer) {
        if (player !== exo) return
        replacePlayer = null
        finishTransition()
        main.removeCallbacks(clock)
        player.removeListener(this)
        player.removeAnalyticsListener(mixer)
        if (Build.VERSION.SDK_INT >= 30) routes?.close()
        routes = null
        audioTrack = null
        renderers = null
        exo = null
        request = request?.copy(startMs = state.value.positionMs,
            autoplay = player.playWhenReady && !state.value.ended && state.value.error == null)
        snapshot.value = state.value.copy(playing = false, buffering = false, route = null, output = null,
            outputBackend = null, outputExclusive = null, outputFloat = null, decoded = null, decodedFloat = null)
    }

    override suspend fun warmStart(target: PlayTarget.File) {
        val uri = Uri.parse(target.uri)
        if (uri.scheme != ContentResolver.SCHEME_FILE && uri.scheme != ContentResolver.SCHEME_CONTENT) return
        // Leave the bytes in the OS page cache, not in a second player or an app cache.
        checkNotNull(context.contentResolver.openInputStream(uri)).use { stream ->
            val buffer = ByteArray(16 * 1024)
            var left = 256 * 1024
            while (left > 0) {
                currentCoroutineContext().ensureActive()
                val count = stream.read(buffer, 0, minOf(buffer.size, left))
                if (count <= 0) break
                left -= count
            }
        }
    }

    override fun load(request: PlayRequest) {
        finishTransition()
        if (request.target !is PlayTarget.File) {
            stop()
            snapshot.value = state.value.copy(ref = request.track.ref, error = text(Res.string.android_provider_player_required))
            return
        }
        if (request.outputMode == OutputMode.EXCLUSIVE && (Build.VERSION.SDK_INT < 34 || state.value.volume != 1f)) {
            stop()
            snapshot.value = state.value.copy(ref = request.track.ref, error = text(Res.string.output_exclusive_unavailable))
            return
        }
        start(request)
    }

    private fun start(request: PlayRequest) {
        this.request = request
        serial++
        snapshot.value = PlaybackState(ref = request.track.ref, volume = state.value.volume,
            positionMs = request.startMs, durationMs = request.track.durationMs, buffering = true)
        val player = exo
        if (player != null) {
            if (renderers?.mode != request.outputMode || request.outputMode == OutputMode.EXCLUSIVE) {
                // Mixer preferences belong to the UID. Finish releasing the old player before a new negotiation.
                val next = createPlayer(request.outputMode)
                next.volume = state.value.volume
                main.removeCallbacks(clock)
                player.removeListener(this)
                player.removeAnalyticsListener(mixer)
                audioTrack = null
                observe(next)
                checkNotNull(replacePlayer)(next)
                player.release()
                prepare(next, request)
            } else prepare(player, request)
        } else {
            // The service starts on the user's playback request. Media3 promotes it once playing.
            try {
                context.startService(service)
                awaitingServiceStart = true
            } catch (_: IllegalStateException) {
                awaitingServiceStart = false
                snapshot.value = state.value.copy(buffering = false, error = text(Res.string.android_open_to_play))
            }
        }
    }

    private fun prepare(player: ExoPlayer, item: PlayRequest) {
        val track = item.track
        val metadata = MediaMetadata.Builder()
            .setTitle(track.title).setArtist(track.artist).setAlbumTitle(track.album)
            .setArtworkUri(track.cover?.let { cover ->
                if (cover.startsWith("http://", ignoreCase = true) || cover.startsWith("https://", ignoreCase = true)) {
                    Uri.parse(cover)
                } else {
                    Uri.fromFile(File(cover))
                }
            })
            .setMediaType(when {
                track.live -> MediaMetadata.MEDIA_TYPE_RADIO_STATION
                track.video -> MediaMetadata.MEDIA_TYPE_VIDEO
                else -> MediaMetadata.MEDIA_TYPE_MUSIC
            }).build()
        val uriText = (item.target as PlayTarget.File).uri
        val cleanPath = uriText.substringBefore('?')
        val mimeType = when {
            cleanPath.endsWith(".m3u8", ignoreCase = true) -> MimeTypes.APPLICATION_M3U8
            cleanPath.endsWith(".wav", ignoreCase = true) -> MimeTypes.AUDIO_WAV
            else -> null
        }
        val media = MediaItem.Builder().setMediaId(serial.toString())
            .setUri(uriText)
            .apply { if (mimeType != null) setMimeType(mimeType) }
            .setMediaMetadata(metadata).build()
        player.setMediaItem(media, item.startMs.coerceAtLeast(0))
        player.playWhenReady = item.autoplay
        player.prepare()
    }

    override fun crossfade(request: PlayRequest, durationMs: Long) {
        val old = exo
        val replace = replacePlayer
        if (old == null || replace == null || !old.isPlaying || !request.autoplay ||
            renderers?.mode != request.outputMode || request.outputMode == OutputMode.EXCLUSIVE ||
            request.target !is PlayTarget.File || durationMs <= 0) return load(request)

        finishTransition()
        val next = createPlayer(request.outputMode)
        next.volume = 0f
        // Only the incoming player handles audio focus. The tail follows its pauses and suppression.
        old.setAudioAttributes(old.audioAttributes, false)
        old.removeAnalyticsListener(mixer)
        audioTrack = null
        main.removeCallbacks(clock)
        transition = Transition(old, next, request.startMs.coerceAtLeast(0), durationMs)
        fading.value = state.value.ref
        observe(next)
        try {
            start(request)
        } catch (e: Exception) {
            finishTransition()
            throw e
        } finally {
            // Keep service ownership in sync even if preparation throws synchronously.
            replace(next)
        }
    }

    private inner class Transition(
        val outgoing: ExoPlayer,
        val incoming: ExoPlayer,
        val startMs: Long,
        val durationMs: Long
    ) : Runnable {
        private var progress = 0f

        fun sync() {
            main.removeCallbacks(this)
            outgoing.playWhenReady = incoming.playWhenReady &&
                incoming.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE
            if (incoming.isPlaying) run()
        }

        override fun run() {
            if (!incoming.isPlaying) return
            // Media time freezes while paused or buffering. Account for time spent opening the new file.
            val elapsed = (incoming.currentPosition - startMs).coerceAtLeast(0)
            val remaining = outgoing.duration.takeIf { it > 0 }?.minus(outgoing.currentPosition)
            if (elapsed >= durationMs || (remaining != null && remaining <= 0)) return finishTransition()
            val window = if (remaining == null) durationMs else minOf(durationMs, elapsed + remaining)
            progress = (elapsed.toFloat() / window).coerceAtLeast(progress)
            applyGains()
            main.postDelayed(this, 25)
        }

        fun applyGains() {
            val angle = progress * PI / 2
            val volume = state.value.volume
            incoming.volume = volume * sin(angle).toFloat()
            outgoing.volume = volume * cos(angle).toFloat()
        }
    }

    override fun finishTransition() {
        val fade = transition ?: run {
            fading.value = null
            return
        }
        transition = null
        fading.value = null
        main.removeCallbacks(fade)
        fade.outgoing.removeListener(this)
        fade.outgoing.volume = 0f
        fade.incoming.volume = state.value.volume
        fade.outgoing.release()
    }

    override fun onEvents(player: Player, events: Player.Events) {
        if (transition != null && events.size() == 1 && events.contains(Player.EVENT_VOLUME_CHANGED)) return
        val current = exo ?: return
        if (player === transition?.outgoing) {
            if (player.playbackState == Player.STATE_ENDED || player.playerError != null) finishTransition()
            return
        }
        if (player !== current || request == null) return
        if (request?.outputMode == OutputMode.EXCLUSIVE && player.playbackState == Player.STATE_READY &&
            !player.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO)) return failExclusive()
        if (player.playbackState == Player.STATE_ENDED || player.playbackState == Player.STATE_IDLE) {
            finishTransition()
        } else transition?.sync()
        main.removeCallbacks(clock)
        clock.run()
        if (player === exo && player.currentMediaItem?.mediaId == serial.toString() &&
            events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED) && player.playbackState == Player.STATE_ENDED) {
            onTransport(Transport.ENDED)
        }
    }

    private fun publish(player: ExoPlayer) {
        val item = request ?: return
        if (player.currentMediaItem?.mediaId != serial.toString()) return
        val ready = player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_ENDED
        val pcm = renderers?.decoded?.takeIf { ready }
        val exclusive = item.outputMode == OutputMode.EXCLUSIVE
        val route = renderers?.verifiedRoute?.takeIf { player.isPlaying }
        val track = audioTrack?.takeIf { ready && (!exclusive || route != null) }
        snapshot.value = state.value.copy(
            positionMs = player.currentPosition.coerceAtLeast(0),
            durationMs = player.duration.takeIf { it > 0 } ?: item.track.durationMs,
            playing = player.isPlaying, buffering = player.playbackState == Player.STATE_BUFFERING,
            ended = player.playbackState == Player.STATE_ENDED,
            volume = transitionVolume ?: player.volume, rate = player.playbackParameters.speed,
            format = if (ready) item.streamInfo(player) else null,
            decoded = pcm?.let { AudioFormat(codec = "PCM", sampleRate = it.sampleRate,
                channels = it.channelCount, bitDepth = pcmBits(it.pcmEncoding)) },
            decodedFloat = pcm?.let { it.pcmEncoding == C.ENCODING_PCM_FLOAT },
            output = track?.mixerInfo(),
            outputBackend = track?.let { "AudioTrack" },
            outputExclusive = track?.let { exclusive },
            outputFloat = track?.let { it.encoding == C.ENCODING_PCM_FLOAT },
            route = if (exclusive) route else if (Build.VERSION.SDK_INT >= 30) routes?.name else null,
            error = player.playerError?.let { error ->
                android.util.Log.w("AndroidPlayback", "Playback failed code=${error.errorCode}", error)
                if (exclusive && (error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED ||
                        error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED ||
                        error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                        error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED)) {
                    return@let text(Res.string.output_exclusive_unavailable)
                }
                when (error.errorCode) {
                    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> text(Res.string.android_file_missing)
                    PlaybackException.ERROR_CODE_IO_NO_PERMISSION -> text(Res.string.android_access_expired)
                    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> text(Res.string.android_unsupported_format)
                    else -> text(Res.string.android_playback_failed, error.errorCode.toString())
                }
            }
        )
    }

    override fun play() {
        val item = request ?: return
        val player = exo
        if (player == null || state.value.error != null) {
            load(item.copy(startMs = if (state.value.ended) 0 else state.value.positionMs, autoplay = true))
            return
        }
        if (player.playbackState == Player.STATE_ENDED) player.seekToDefaultPosition()
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
        player.play()
    }

    override fun pause() {
        request = request?.copy(autoplay = false)
        transition?.outgoing?.pause()
        exo?.pause()
    }

    override fun seek(positionMs: Long) {
        val item = request ?: return
        if (item.track.live) return
        finishTransition()
        val target = positionMs.coerceAtLeast(0)
        if (exo == null) request = item.copy(startMs = target)
        else exo?.seekTo(target)
        snapshot.value = state.value.copy(positionMs = target, ended = false)
    }

    override fun volume(value: Float) {
        if (request?.outputMode == OutputMode.EXCLUSIVE && value != 1f) return failExclusive()
        val volume = value.coerceIn(0f, 1f)
        snapshot.value = state.value.copy(volume = volume)
        transition?.applyGains() ?: exo?.setVolume(volume)
    }

    override fun stop() {
        finishTransition()
        request = null
        awaitingServiceStart = false
        audioTrack = null
        main.removeCallbacks(clock)
        exo?.stop()
        exo?.clearMediaItems()
        snapshot.value = PlaybackState(volume = state.value.volume)
        // Source changes can synchronously replace the item; don't tear down its new player.
        main.post {
            // Stop is asynchronous. A subsequent load must start the service again rather than
            // enqueueing a new track on the player that is about to be destroyed.
            if (request == null && context.stopService(service)) exo?.let(::detach)
        }
    }

    override fun release() {
        onTransport = {}
        stop()
    }
}

@RequiresApi(30)
private class Routes(context: Context, private val changed: () -> Unit) : MediaRouter2.ControllerCallback() {
    private val router = MediaRouter2.getInstance(context)
    var name: String? = router.systemController.selectedRoutes.firstOrNull()?.name?.toString()
        private set

    init { router.registerControllerCallback(context.mainExecutor, this) }

    override fun onControllerUpdated(controller: MediaRouter2.RoutingController) {
        name = controller.selectedRoutes.firstOrNull()?.name?.toString()
        changed()
    }

    fun close() = router.unregisterControllerCallback(this)
}
