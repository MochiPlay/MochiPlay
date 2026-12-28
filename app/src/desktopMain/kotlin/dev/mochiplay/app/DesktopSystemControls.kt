package dev.mochiplay.app

import dev.mochiplay.i18n.*
import dev.mochiplay.provider.PlaybackSession
import dev.mochiplay.provider.PlaybackState
import dev.mochiplay.provider.Track
import dev.mochiplay.provider.Transport
import dev.nucleusframework.media.control.MediaControlEvent
import dev.nucleusframework.media.control.MediaControlService
import dev.nucleusframework.media.control.MediaMetadata
import dev.nucleusframework.media.control.MediaPlaybackState
import dev.nucleusframework.media.control.MediaPlaybackStatus
import java.io.File
import java.net.URI
import kotlin.math.abs
import javax.swing.SwingUtilities

/** Publish a single OS session. The app, not the system service, owns the queue. */
internal class DesktopSystemControls(private val session: PlaybackSession) {
    private var track: Track? = null
    private var last: PlaybackState? = null

    fun attach(item: Track) {
        if (!MediaControlService.isAvailable()) return
        if (track == null) {
            MediaControlService.configure(displayName = text(Res.string.desktop_app_name))
            MediaControlService.attach(::handle)
        }
        track = item
        last = null
    }

    fun update(state: PlaybackState) {
        val item = track ?: return
        val previous = last
        if (previous?.durationMs != state.durationMs) {
            MediaControlService.setMetadata(
                MediaMetadata(
                    title = item.title,
                    artist = item.artist,
                    album = item.album,
                    coverUrl = item.cover?.takeIf { it.isNotBlank() }?.let { raw ->
                        val scheme = runCatching { URI(raw).scheme?.lowercase() }.getOrNull()
                        when (scheme) {
                            "http", "https", "file" -> raw
                            else -> runCatching { File(raw).toPath().toUri().toASCIIString() }.getOrNull()
                        }
                    },
                    duration = state.durationMs.takeIf { it > 0 && !item.live },
                ),
            )
        }
        if (state.volume != previous?.volume) MediaControlService.setVolume(state.volume.toDouble())
        if (state == previous) return
        if (previous != null && state.playing == previous.playing && state.ended == previous.ended &&
            state.volume == previous.volume && state.durationMs == previous.durationMs &&
            abs(state.positionMs - previous.positionMs) < 1000 && state.playing
        ) return
        val status = when {
            state.playing -> MediaPlaybackStatus.PLAYING
            state.ended || state.error != null -> MediaPlaybackStatus.STOPPED
            else -> MediaPlaybackStatus.PAUSED
        }
        MediaControlService.setPlaybackState(MediaPlaybackState(status, state.positionMs.takeUnless { item.live }))
        last = state
    }

    fun detach() {
        if (track == null) return
        track = null
        last = null
        MediaControlService.setPlaybackState(MediaPlaybackState(MediaPlaybackStatus.STOPPED))
        MediaControlService.setMetadata(MediaMetadata())
        MediaControlService.detach()
    }

    private fun handle(event: MediaControlEvent) {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater { handle(event) }
            return
        }
        val item = track ?: return
        val state = session.state.value
        when (event) {
            MediaControlEvent.Play -> session.play()
            MediaControlEvent.Pause -> session.pause()
            MediaControlEvent.Toggle -> if (state.playing) session.pause() else session.play()
            MediaControlEvent.Next -> if (!item.live) session.onTransport(Transport.NEXT)
            MediaControlEvent.Previous -> if (!item.live) session.onTransport(Transport.PREVIOUS)
            MediaControlEvent.Stop -> {
                session.pause()
                if (!item.live) session.seek(0)
            }
            is MediaControlEvent.SeekBy -> if (!item.live) session.seek(state.positionMs + event.offsetMs)
            is MediaControlEvent.SetPosition -> if (!item.live) session.seek(event.positionMs)
            is MediaControlEvent.SetVolume -> session.volume(event.volume.toFloat())
            else -> Unit
        }
    }
}
