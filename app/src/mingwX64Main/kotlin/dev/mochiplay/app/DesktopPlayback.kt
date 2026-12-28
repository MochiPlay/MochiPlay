package dev.mochiplay.app

import androidx.compose.foundation.Image
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import dev.mochiplay.i18n.*
import dev.mochiplay.provider.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.FileSystem
import okio.Path.Companion.toPath
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Image as SkiaImage
import kotlin.math.roundToInt
import kotlin.time.TimeSource

/** Commands are issued by the window thread. Only the playback worker touches the mpv handle. */
internal class DesktopDeck(private val scope: CoroutineScope) : PlaybackSession {
    private val current = MutableStateFlow(PlaybackState())
    override val state = current.asStateFlow()
    override var onTransport: (Transport) -> Unit = {}
    private val engineLock = Mutex()
    private var playback: Job? = null
    private var active by mutableStateOf<Session?>(null)

    private data class Controls(val play: Boolean, val volume: Float, val seek: Long, val serial: Long = 0)

    private class Session(val request: PlayRequest, initial: PlaybackState) {
        val controls = MutableStateFlow(Controls(request.autoplay, initial.volume, initial.positionMs))
        val viewport = MutableStateFlow(IntSize.Zero)
        val frame = MutableStateFlow<ImageBitmap?>(null)
    }

    @Composable
    fun Video(modifier: Modifier) {
        val session = active ?: return
        if (!session.request.track.video) return
        DisposableEffect(session) { onDispose { session.viewport.value = IntSize.Zero } }
        val frame by session.frame.collectAsState()
        val area = modifier.onSizeChanged { session.viewport.value = it }
        val image = frame
        if (image == null) androidx.compose.foundation.layout.Box(area) else Image(image, null, area)
    }

    override fun load(request: PlayRequest) {
        playback?.cancel()
        val track = request.track
        val initial = PlaybackState(
            ref = track.ref, positionMs = if (track.live) 0 else request.startMs.coerceAtLeast(0),
            durationMs = if (track.live) 0 else track.durationMs, buffering = true, volume = current.value.volume,
        )
        current.value = initial
        val session = Session(request, initial)
        active = session
        playback = scope.launch {
            try {
                val uri = (request.target as? PlayTarget.File)?.uri
                val path = uri?.let(::windowsFilePath)
                if (uri == null || path == null && !loopback.matches(uri)) {
                    fail(text(Res.string.desktop_source_error))
                    return@launch
                }
                val ended = withContext(Dispatchers.Default) {
                    engineLock.withLock {
                        if (path != null && FileSystem.SYSTEM.metadataOrNull(path.toPath())?.isRegularFile != true) {
                            throw okio.FileNotFoundException(path)
                        }
                        val pcm = path?.let { readPcmWave(it.toPath()) }
                        val media = pcm?.let { "slice://${it.start}-${it.end}@$path" } ?: path ?: uri
                        val isLoopback = path == null && loopback.matches(uri)
                        NativeMpv(video = track.video, pcm = pcm, allowReferences = isLoopback, outputMode = request.outputMode).use { player ->
                            session.playMedia(player, media, initial)
                        }
                    }
                }
                if (ended.reason == MpvEvent.EOF && ended.error >= 0) {
                    val last = current.value
                    current.value = last.withoutOutput().copy(
                        positionMs = last.durationMs.takeIf { it > 0 } ?: last.positionMs,
                        ended = true, buffering = false, playing = false,
                    )
                    onTransport(Transport.ENDED)
                } else fail(when (ended.error) {
                    -13 -> text(Res.string.desktop_file_unavailable)
                    -14 -> if (request.outputMode == OutputMode.EXCLUSIVE) text(Res.string.output_exclusive_unavailable) else text(Res.string.desktop_play_failed)
                    -17 -> text(Res.string.desktop_unsupported_format)
                    -18 -> text(Res.string.desktop_decode_failed)
                    else -> text(Res.string.desktop_play_failed)
                })
            } catch (e: CancellationException) {
                throw e
            } catch (_: ExclusiveOutputUnavailable) {
                if (active === session) fail(text(Res.string.output_exclusive_unavailable))
            } catch (_: MissingMpv) {
                fail(text(Res.string.desktop_runtime_missing))
            } catch (_: okio.FileNotFoundException) {
                fail(text(Res.string.desktop_file_unavailable))
            } catch (_: Exception) {
                fail(text(Res.string.desktop_open_failed))
            }
        }
    }

    private suspend fun Session.playMedia(player: NativeMpv, media: String, initial: PlaybackState): MpvEvent {
        val track = request.track
        var applied = controls.value
        val exclusive = request.outputMode == OutputMode.EXCLUSIVE
        val source = request.variant?.format ?: track.variants.firstOrNull()?.format
        val audio = MpvAudio(player::get)
        var ready = !exclusive
        if (!exclusive) player.set("volume", (applied.volume * 100).toString())
        if (applied.seek > 0) player.set("start", (applied.seek / 1000.0).toString())
        player.set("pause", if (ready && applied.play) "no" else "yes")
        check(player.command("loadfile", media, "replace"))
        var loaded = false
        var seeking = false
        var last = initial
        var refresh = true
        var checkFormat = true
        var clock = TimeSource.Monotonic.markNow()
        var formatClock = clock
        val video = if (track.video) VideoFrames() else null
        while (true) {
            currentCoroutineContext().ensureActive()
            while (true) {
                val event = player.event()
                when (event.type) {
                    MpvEvent.NONE -> break
                    MpvEvent.END -> return event
                    MpvEvent.LOADED -> { loaded = true; refresh = true }
                    MpvEvent.AUDIO_RECONFIG -> { checkFormat = true; refresh = true }
                    MpvEvent.RESTART -> { seeking = false; refresh = true }
                }
            }
            val desired = controls.value
            if (!exclusive && desired.volume != applied.volume) player.set("volume", (desired.volume * 100).toString())
            if (ready && desired.play != applied.play) {
                player.set("pause", if (desired.play) "no" else "yes")
                refresh = true
            }
            val seek = desired.serial != applied.serial
            if (loaded && seek) {
                seeking = player.command("seek", (desired.seek / 1000.0).toString(), "absolute+exact")
                refresh = true
            }
            applied = if (!loaded && seek) desired.copy(serial = applied.serial) else desired
            if (loaded && (refresh || clock.elapsedNow().inWholeMilliseconds >= 100)) {
                if (checkFormat || formatClock.elapsedNow().inWholeMilliseconds >= (if (exclusive) 100 else 1000)) {
                    val sample = if (exclusive) audio.exclusiveSample(last, source) else audio.sample(last, source)
                    if (sample != null) {
                        last = sample
                        if (!ready && desired.play) {
                            currentCoroutineContext().ensureActive()
                            player.set("pause", "no")
                        }
                        ready = true
                        checkFormat = false
                        formatClock = TimeSource.Monotonic.markNow()
                    }
                }
                // Do not extrapolate the requested seek position until mpv resumes its clock.
                val buffering = !ready || seeking || player.get("paused-for-cache") == "yes"
                val position = if (seeking) desired.seek else player.millis("time-pos") ?: last.positionMs
                last = last.copy(
                    playing = desired.play && !buffering, buffering = buffering,
                    durationMs = if (track.live) 0 else player.millis("duration") ?: last.durationMs,
                    positionMs = position, volume = desired.volume,
                )
                // A newer command or request can arrive while mpv is reporting the old position.
                withContext(scope.coroutineContext.minusKey(Job)) {
                    val latest = controls.value
                    if (active === this@playMedia && latest.serial == desired.serial && latest.play == desired.play) {
                        current.value = last.copy(volume = latest.volume)
                    }
                }
                refresh = false
                clock = TimeSource.Monotonic.markNow()
            }
            if (video != null && loaded) video.draw(player, viewport.value)?.let { frame.value = it }
            delay(when {
                !loaded || !ready || seeking -> 16L
                video != null && desired.play -> 16L
                else -> 50L
            })
        }
    }

    override fun play() {
        val session = active ?: return
        if (current.value.ended || current.value.error != null) load(session.request.copy(startMs = 0, autoplay = true))
        else session.controls.value = session.controls.value.copy(play = true)
    }

    override fun pause() {
        val session = active ?: return
        session.controls.value = session.controls.value.copy(play = false)
    }

    override fun seek(positionMs: Long) {
        val session = active ?: return
        if (session.request.track.live) return
        val last = current.value
        val target = positionMs.coerceIn(0, last.durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE)
        if (last.ended) return load(session.request.copy(startMs = target, autoplay = false))
        val before = session.controls.value
        session.controls.value = before.copy(seek = target, serial = before.serial + 1)
        current.value = last.copy(positionMs = target, buffering = true, playing = false)
    }

    override fun volume(value: Float) {
        if (active?.request?.outputMode == OutputMode.EXCLUSIVE) return
        val level = value.coerceIn(0f, 1f)
        active?.let { it.controls.value = it.controls.value.copy(volume = level) }
        current.value = current.value.copy(volume = level)
    }

    override fun stop() {
        playback?.cancel()
        playback = null
        active = null
        current.value = PlaybackState(volume = current.value.volume)
    }

    override fun release() {
        stop()
        onTransport = {}
    }

    private fun fail(message: String) {
        current.value = current.value.withoutOutput().copy(playing = false, buffering = false, error = message)
    }
}

private val loopback = Regex("""http://(?:127\.0\.0\.1|localhost|\[::1])(?::\d{1,5})?(?:/[^\s\\\p{Cc}]*)?""", RegexOption.IGNORE_CASE)

internal fun localAudioPath(uri: String) = windowsFilePath(uri)?.toPath()

private class VideoFrames {
    private var size = IntSize.Zero
    private var pixels = ByteArray(0)

    fun draw(player: NativeMpv, viewport: IntSize): ImageBitmap? {
        // mpv must keep receiving presentation acknowledgements even when the full player is hidden.
        val scale = minOf(1f, 1280f / maxOf(1, viewport.width, viewport.height))
        val target = IntSize((viewport.width * scale).roundToInt(), (viewport.height * scale).roundToInt())
        val resized = size != target
        if (resized) {
            size = target
            pixels = ByteArray(size.width * size.height * 4)
        }
        if (!player.renderFrame(size.width, size.height, pixels, resized)) return null
        val info = ImageInfo.makeN32(size.width, size.height, ColorAlphaType.OPAQUE)
        val image = SkiaImage.makeRaster(info, pixels, size.width * 4)
        return try { image.toComposeImageBitmap() } finally { image.close() }
    }
}
