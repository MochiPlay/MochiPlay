package dev.mochiplay.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import dev.mochiplay.i18n.*
import dev.mochiplay.provider.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import okio.Buffer
import okio.FileSystem
import okio.use
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.time.TimeSource

/** One visible transport. The second audio deck only runs during a local transition. */
internal class DesktopPlayback(private val scope: CoroutineScope) : CrossfadePlayback {
    val controls = DesktopSystemControls(this)
    private val current = MutableStateFlow(PlaybackState())
    override val state = current.asStateFlow()
    private val fading = MutableStateFlow<MediaRef?>(null)
    override val outgoingRef = fading.asStateFlow()
    override var onTransport: (Transport) -> Unit = {}
    private var front by mutableStateOf(DesktopDeck(scope))
    private var outgoing: DesktopDeck? = null
    private var observer: Job? = null
    private var ramp: Job? = null
    private var level = 1f
    private var progress = 1f
    private var paused = false
    private var exclusive: PlayRequest? = null

    @Composable
    fun Video(modifier: Modifier) = front.Video(modifier)

    override suspend fun warmStart(target: PlayTarget.File) {
        val path = localAudioPath(target.uri) ?: return
        // Let the OS page cache serve mpv. No duplicate byte array or idle decoder.
        FileSystem.SYSTEM.source(path).use { source ->
            val scratch = Buffer()
            var left = 256L * 1024
            while (left > 0) {
                currentCoroutineContext().ensureActive()
                val count = source.read(scratch, minOf(left, 16L * 1024))
                if (count <= 0) break
                scratch.clear()
                left -= count
            }
        }
    }

    override fun load(request: PlayRequest) {
        finishTransition()
        exclusive = request.takeIf { it.outputMode == OutputMode.EXCLUSIVE }
        if (exclusive != null && (level != 1f || !request.autoplay)) {
            stopDeck()
            paused = true
            current.value = PlaybackState(
                ref = request.track.ref, volume = level,
                positionMs = if (request.track.live) 0 else request.startMs.coerceAtLeast(0),
                durationMs = if (request.track.live) 0 else request.track.durationMs,
                error = if (level == 1f) null else text(Res.string.output_volume_required),
            )
            if (level == 1f) {
                controls.attach(request.track)
                controls.update(current.value)
            } else controls.detach()
            return
        }
        start(request)
    }

    private fun start(request: PlayRequest) {
        observer?.cancel()
        paused = !request.autoplay
        val deck = front
        deck.onTransport = { event ->
            if (front === deck) {
                if (event == Transport.ENDED) finishTransition()
                onTransport(event)
            }
        }
        if (exclusive == null) deck.volume(if (outgoing == null) level else 0f)
        deck.load(request)
        controls.attach(request.track)
        observer = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            deck.state.collect { sample ->
                if (sample.ref != request.track.ref) return@collect
                if (sample.error != null) {
                    finishTransition()
                    controls.detach()
                }
                val visible = sample.copy(volume = level)
                if (visible != current.value) {
                    current.value = visible
                    controls.update(visible)
                }
            }
        }
    }

    override fun crossfade(request: PlayRequest, durationMs: Long) {
        if (exclusive != null || request.outputMode == OutputMode.EXCLUSIVE) return load(request)
        if (durationMs <= 0 || !front.state.value.playing || !request.autoplay) return load(request)
        finishTransition()
        outgoing = front
        fading.value = outgoing?.state?.value?.ref
        outgoing?.onTransport = {}
        front = DesktopDeck(scope)
        progress = 0f
        start(request)
        if (outgoing == null) return
        ramp = scope.launch {
            var mark = TimeSource.Monotonic.markNow()
            var elapsed = 0L
            while (isActive) {
                delay(25)
                val delta = mark.elapsedNow().inWholeMilliseconds
                mark = TimeSource.Monotonic.markNow()
                val sample = front.state.value
                val old = outgoing?.state?.value ?: break
                if (old.ended || old.error != null || sample.error != null || sample.ended) break
                if (paused || !sample.playing || sample.buffering) continue
                elapsed += delta
                // Opening the second file consumes part of the remaining tail.
                val remaining = old.durationMs - old.positionMs
                val window = if (old.durationMs > 0) minOf(durationMs, elapsed + remaining) else durationMs
                if (elapsed >= window) break
                progress = maxOf(progress, elapsed.toFloat() / window)
                applyGains()
            }
            finishTransition()
        }
    }

    private fun applyGains() {
        val angle = progress * PI / 2
        front.volume(level * sin(angle).toFloat())
        outgoing?.volume(level * cos(angle).toFloat())
    }

    override fun finishTransition() {
        val old = outgoing ?: run {
            fading.value = null
            return
        }
        outgoing = null
        fading.value = null
        ramp?.cancel()
        ramp = null
        old.release()
        progress = 1f
        front.volume(level)
    }

    override fun play() {
        val request = exclusive
        if (request != null) {
            val state = current.value
            if (paused || state.ended || state.error != null) {
                load(request.copy(startMs = if (state.ended) 0 else state.positionMs, autoplay = true))
            }
            return
        }
        paused = false
        outgoing?.takeIf { !it.state.value.ended }?.play()
        front.play()
    }

    override fun pause() {
        paused = true
        if (exclusive != null) {
            // Pausing mpv alone holds WASAPI exclusive. Keep the transport but relinquish the device.
            stopDeck()
            current.value = current.value.withoutOutput().copy(playing = false, buffering = false)
            controls.update(current.value)
            return
        }
        outgoing?.pause()
        front.pause()
    }

    override fun seek(positionMs: Long) {
        finishTransition()
        if (exclusive != null && paused) {
            val state = current.value
            if (exclusive?.track?.live != true) {
                val position = positionMs.coerceIn(0L, state.durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE)
                current.value = state.copy(positionMs = position, ended = false)
                controls.update(current.value)
            }
            return
        }
        front.seek(positionMs)
    }

    override fun volume(value: Float) {
        if (exclusive != null) return
        level = value.coerceIn(0f, 1f)
        applyGains()
        current.value = current.value.copy(volume = level)
    }

    private fun stopDeck() {
        observer?.cancel()
        observer = null
        finishTransition()
        front.onTransport = {}
        front.stop()
    }

    override fun stop() {
        exclusive = null
        stopDeck()
        controls.detach()
        current.value = PlaybackState(volume = level)
    }

    override fun release() {
        stop()
        front.release()
        onTransport = {}
    }
}
