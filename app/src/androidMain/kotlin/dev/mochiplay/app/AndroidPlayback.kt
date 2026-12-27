package dev.mochiplay.app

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
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import dev.mochiplay.i18n.*
import dev.mochiplay.provider.PlayRequest
import dev.mochiplay.provider.PlayTarget
import dev.mochiplay.provider.PlaybackSession
import dev.mochiplay.provider.PlaybackState
import dev.mochiplay.provider.Transport
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/** Service-owned ExoPlayer, with a process-owned transport so Activity replacement never interrupts music. */
@OptIn(UnstableApi::class)
internal class AndroidPlayback(private val context: Context) : PlaybackSession, Player.Listener {
    private val service = Intent(context, MochiPlaybackService::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val snapshot = MutableStateFlow(PlaybackState())
    override val state = snapshot.asStateFlow()
    override var onTransport: (Transport) -> Unit = {}
    var exo by mutableStateOf<ExoPlayer?>(null)
        private set
    private var request: PlayRequest? = null
    private var serial = 0L
    private var audioTrack: AudioSink.AudioTrackConfig? = null
    private var routes: Routes? = null

    private val mixer = object : AnalyticsListener {
        override fun onAudioTrackInitialized(eventTime: AnalyticsListener.EventTime, audioTrackConfig: AudioSink.AudioTrackConfig) {
            audioTrack = audioTrackConfig
        }
        override fun onAudioTrackReleased(eventTime: AnalyticsListener.EventTime, audioTrackConfig: AudioSink.AudioTrackConfig) {
            if (audioTrack === audioTrackConfig) audioTrack = null
        }
    }
    private val clock = object : Runnable {
        override fun run() {
            val player = exo ?: return
            publish(player)
            if (player.isPlaying) main.postDelayed(this, 150)
        }
    }

    internal fun attach(player: ExoPlayer) {
        exo = player
        player.volume = state.value.volume
        player.addListener(this)
        player.addAnalyticsListener(mixer)
        if (Build.VERSION.SDK_INT >= 30) routes = Routes(context) { publish(player) }
        request?.let { prepare(player, it) }
    }

    internal fun detach(player: ExoPlayer) {
        main.removeCallbacks(clock)
        player.removeListener(this)
        player.removeAnalyticsListener(mixer)
        if (Build.VERSION.SDK_INT >= 30) routes?.close()
        routes = null
        audioTrack = null
        exo = null
        snapshot.value = state.value.copy(playing = false, buffering = false, route = null, output = null)
    }

    override fun load(request: PlayRequest) {
        if (request.target !is PlayTarget.File) {
            stop()
            snapshot.value = state.value.copy(ref = request.track.ref, error = text(Res.string.android_provider_player_required))
            return
        }
        this.request = request
        serial++
        snapshot.value = PlaybackState(ref = request.track.ref, volume = state.value.volume,
            positionMs = request.startMs, durationMs = request.track.durationMs, buffering = true)
        val player = exo
        if (player != null) {
            prepare(player, request)
        } else {
            // The service starts on the user's playback request. Media3 promotes it once playing.
            try {
                context.startService(service)
            } catch (_: IllegalStateException) {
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
        val media = MediaItem.Builder().setMediaId(serial.toString())
            .setUri((item.target as PlayTarget.File).uri).setMediaMetadata(metadata).build()
        player.setMediaItem(media, item.startMs.coerceAtLeast(0))
        player.playWhenReady = item.autoplay
        player.prepare()
    }

    override fun onEvents(player: Player, events: Player.Events) {
        val current = exo ?: return
        if (player !== current || request == null) return
        main.removeCallbacks(clock)
        clock.run()
        if (events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED) && player.playbackState == Player.STATE_ENDED) {
            onTransport(Transport.ENDED)
        }
    }

    private fun publish(player: ExoPlayer) {
        val item = request ?: return
        if (player.currentMediaItem?.mediaId != serial.toString()) return
        val ready = player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_ENDED
        val localFormat = if ((item.target as? PlayTarget.File)?.uri?.startsWith("content:") == true) {
            item.track.variants.singleOrNull()?.format
        } else null
        val sourceFormat = item.variant?.format ?: localFormat
        snapshot.value = state.value.copy(
            positionMs = player.currentPosition.coerceAtLeast(0),
            durationMs = player.duration.takeIf { it > 0 } ?: item.track.durationMs,
            playing = player.isPlaying, buffering = player.playbackState == Player.STATE_BUFFERING,
            ended = player.playbackState == Player.STATE_ENDED,
            volume = player.volume, rate = player.playbackParameters.speed,
            format = if (ready) player.audioFormat?.streamInfo(sourceFormat) ?: localFormat else null,
            output = if (ready) audioTrack?.mixerInfo() else null,
            route = if (Build.VERSION.SDK_INT >= 30) routes?.name else null,
            error = player.playerError?.let { error ->
                android.util.Log.w("AndroidPlayback", "Playback failed code=${error.errorCode} uri=${(item.target as? PlayTarget.File)?.uri}", error)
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
        if (player == null) {
            load(item.copy(startMs = if (state.value.ended) 0 else state.value.positionMs, autoplay = true))
            return
        }
        if (player.playbackState == Player.STATE_ENDED) player.seekToDefaultPosition()
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
        player.play()
    }

    override fun pause() {
        request = request?.copy(autoplay = false)
        exo?.pause()
    }

    override fun seek(positionMs: Long) {
        val item = request ?: return
        if (item.track.live) return
        val target = positionMs.coerceAtLeast(0)
        if (exo == null) request = item.copy(startMs = target)
        else exo?.seekTo(target)
        snapshot.value = state.value.copy(positionMs = target, ended = false)
    }

    override fun volume(value: Float) {
        val volume = value.coerceIn(0f, 1f)
        snapshot.value = state.value.copy(volume = volume)
        exo?.volume = volume
    }

    override fun stop() {
        request = null
        main.removeCallbacks(clock)
        exo?.stop()
        exo?.clearMediaItems()
        snapshot.value = PlaybackState(volume = state.value.volume)
        // Source changes can synchronously replace the item; don't tear down its new player.
        main.post { if (request == null) context.stopService(service) }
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
