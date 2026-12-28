package dev.mochiplay.app

import android.app.PendingIntent
import android.content.Intent
import androidx.annotation.OptIn
import androidx.compose.runtime.snapshotFlow
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import dev.mochiplay.provider.Action
import dev.mochiplay.provider.Transport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@OptIn(UnstableApi::class)
class MochiPlaybackService : MediaSessionService() {
    private lateinit var exo: ExoPlayer
    private lateinit var session: MediaSession
    private val platform get() = (application as AndroidPlatformOwner).platform
    private val playback get() = platform.playback
    private var permissions: Job? = null

    override fun onCreate() {
        super.onCreate()
        exo = playback.createPlayer()
        val launch = requireNotNull(packageManager.getLaunchIntentForPackage(packageName))
        val activity = PendingIntent.getActivity(this, 0, launch,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val controls = SystemControls(exo, playback) { (application as AndroidPlatformOwner).store }
        session = MediaSession.Builder(this, controls)
            .setSessionActivity(activity)
            .build()
        // The app shares this process; there is no Activity-owned controller to bind the service.
        addSession(session)
        playback.attach(exo) { next ->
            exo = next
            controls.follow(next)
        }
        platform.lyrics?.serviceStarted()
        if (exo.mediaItemCount > 0) permissions = controls.watchPermissions()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (exo.mediaItemCount == 0) stopSelf(startId)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        permissions?.cancel()
        platform.lyrics?.serviceStopped()
        playback.detach(exo)
        session.release()
        exo.release()
        super.onDestroy()
    }
}

/** Only the shared store can choose media, edit the queue or resolve another source. */
@OptIn(UnstableApi::class)
private class SystemControls(
    exo: ExoPlayer,
    private val playback: AndroidPlayback,
    private val store: () -> AppStore
) : ForwardingSimpleBasePlayer(exo) {
    fun follow(next: ExoPlayer) = setPlayer(next)

    private fun allowed(action: Action): Boolean {
        if (player.currentMediaItem == null) return false
        val app = store()
        val track = app.current ?: return false
        return track.ref == playback.state.value.ref && app.can(action, track)
    }

    fun watchPermissions(): Job = CoroutineScope(Dispatchers.Main.immediate).launch {
        snapshotFlow { Triple(allowed(Action.PLAY), allowed(Action.SEEK), allowed(Action.SKIP)) }
            .collect { invalidateState() }
    }

    override fun getState(): State {
        val state = super.getState()
        val commands = Player.Commands.Builder().addAllReadOnlyCommands().add(Player.COMMAND_STOP)
        if (player.playWhenReady || allowed(Action.PLAY)) commands.add(Player.COMMAND_PLAY_PAUSE)
        if (allowed(Action.SKIP)) {
            commands.addAll(Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_NEXT,
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
        }
        if (player.isCurrentMediaItemSeekable && allowed(Action.SEEK)) {
            commands.addAll(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                Player.COMMAND_SEEK_BACK, Player.COMMAND_SEEK_FORWARD)
        }
        val result = state.buildUpon().setAvailableCommands(commands.build())
        playback.transitionVolume?.let { result.setVolume(it) }
        return result.build()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        when (seekCommand) {
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM ->
                if (allowed(Action.SKIP)) playback.onTransport(Transport.NEXT)
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM ->
                if (allowed(Action.SKIP)) playback.onTransport(Transport.PREVIOUS)
            else -> if (allowed(Action.SEEK)) store().seek(positionMs)
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        if (!playWhenReady) playback.pause() else if (allowed(Action.PLAY)) playback.play()
        return Futures.immediateVoidFuture()
    }

    override fun handleStop(): ListenableFuture<*> {
        playback.pause()
        playback.finishTransition()
        return super.handleStop()
    }
}
