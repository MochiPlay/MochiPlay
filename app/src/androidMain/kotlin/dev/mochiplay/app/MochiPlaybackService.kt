package dev.mochiplay.app

import android.app.ForegroundServiceStartNotAllowedException
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import androidx.annotation.OptIn
import androidx.compose.runtime.snapshotFlow
import androidx.core.app.NotificationCompat
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.DefaultMediaNotificationProvider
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
    internal companion object {
        const val ACTION_PLAY_REQUEST = "dev.mochiplay.app.action.PLAY_REQUEST"
        private const val TRANSIENT_NOTIFICATION_ID = 242
    }

    private lateinit var exo: ExoPlayer
    private lateinit var controls: SystemControls
    private var session: MediaSession? = null
    private val platform get() = (application as AndroidPlatformOwner).platform
    private val playback get() = platform.playback
    private var permissions: Job? = null

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Media3 1.11.2 sends an actionless foreground start on every notification update.
        // An old one can reach us before this instance's first update. Passing it through
        // would call stopSelf() even when a new app start is queued or already playing.
        val hasOwner = playback.awaitingServiceStart || (session != null && playback.hasPlayRequest)
        val selfStart = intent != null && intent.action == null && hasOwner
        super.onStartCommand(if (selfStart) null else intent, flags, startId)
        when {
            selfStart -> acknowledgeForegroundStart()
            intent?.action == ACTION_PLAY_REQUEST && playback.awaitingServiceStart -> startPlayback()
            (intent == null || intent.action == ACTION_PLAY_REQUEST) && !hasOwner -> stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    // A previous instance may have requested foreground service startup without this
    // instance ever being promoted (for example, a paused load). Fulfil that obligation
    // without requesting another service start or replacing the playback notification.
    private fun acknowledgeForegroundStart() {
        if (Build.VERSION.SDK_INT < 26) return
        if (Build.VERSION.SDK_INT >= 29) {
            if (foregroundServiceType != 0) return
        } else if (isPlaybackOngoing) return
        val channel = DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID
        Util.ensureNotificationChannel(checkNotNull(getSystemService(NotificationManager::class.java)),
            channel, getString(DefaultMediaNotificationProvider.DEFAULT_CHANNEL_NAME_RESOURCE_ID))
        val notification = NotificationCompat.Builder(this, channel)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_DEFERRED)
            .build()
        try {
            startForeground(TRANSIENT_NOTIFICATION_ID, notification)
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (e: IllegalStateException) {
            if (Build.VERSION.SDK_INT < 31 || e !is ForegroundServiceStartNotAllowedException) throw e
            android.util.Log.w("MochiPlaybackService", "Foreground start no longer allowed", e)
        }
    }

    private fun startPlayback() {
        val player = playback.createPlayer()
        if (session == null) {
            val launch = requireNotNull(packageManager.getLaunchIntentForPackage(packageName))
            val activity = PendingIntent.getActivity(this, 0, launch,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            controls = SystemControls(player, playback) { (application as AndroidPlatformOwner).store }
            // The app shares this process; there is no Activity-owned controller to bind the service.
            session = MediaSession.Builder(this, controls)
                .setSessionActivity(activity)
                .build().also(::addSession)
            platform.lyrics?.serviceStarted()
        } else {
            // A bound controller can keep the stopped service and its detached player alive.
            permissions?.cancel()
            controls.follow(player)
            exo.release()
        }
        exo = player
        playback.attach(player) { next ->
            exo = next
            controls.follow(next)
        }
        permissions = controls.watchPermissions()
    }

    override fun onDestroy() {
        session?.let {
            session = null
            permissions?.cancel()
            platform.lyrics?.serviceStopped()
            playback.detach(exo)
            it.release()
            exo.release()
        }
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
