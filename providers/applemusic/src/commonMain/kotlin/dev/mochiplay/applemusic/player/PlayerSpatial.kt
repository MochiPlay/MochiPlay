package dev.mochiplay.applemusic.player

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable

@Serializable
enum class SpatialMode {
    OFF,
    FIXED,
    HEAD_TRACKED,
}

@Serializable
data class HeadPose(
    val yawDeg: Float = 0f,
    val pitchDeg: Float = 0f,
    val rollDeg: Float = 0f,
    val timestampMs: Long = 0L,
) {
    /** Exponential smoothing between previous and target head orientation. */
    fun smoothToward(target: HeadPose, alpha: Float): HeadPose {
        val a = alpha.coerceIn(0f, 1f)
        return HeadPose(
            yawDeg = yawDeg + (target.yawDeg - yawDeg) * a,
            pitchDeg = pitchDeg + (target.pitchDeg - pitchDeg) * a,
            rollDeg = rollDeg + (target.rollDeg - rollDeg) * a,
            timestampMs = target.timestampMs,
        )
    }
}

@Serializable
data class AudioOutputSpec(
    val sampleRateHz: Int = 48000,
    val channels: Int = 2,
    val bitDepth: Int = 16,
    val isFloatingPoint: Boolean = false,
)

@Serializable
data class PlayerEngineState(
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val volume: Float = 1f,
    val spatialMode: SpatialMode = SpatialMode.OFF,
    val headPose: HeadPose = HeadPose(),
    val outputSpec: AudioOutputSpec = AudioOutputSpec(),
    val lastError: String? = null,
)

/**
 * Pure-Kotlin player & spatial/headtrack state controller (`player/`, `audio/`, `spatial/`, `headtrack/`).
 * Concrete OS audio output delegates to MochiPlay's existing Desktop/Android player adapters.
 */
class PlayerStateController {
    private val _state = MutableStateFlow(PlayerEngineState())
    val state: StateFlow<PlayerEngineState> = _state.asStateFlow()

    fun updatePlaying(playing: Boolean, buffering: Boolean = false) {
        _state.value = _state.value.copy(isPlaying = playing, isBuffering = buffering, lastError = null)
    }

    fun updateProgress(positionMs: Long, durationMs: Long = _state.value.durationMs) {
        _state.value = _state.value.copy(positionMs = positionMs.coerceAtLeast(0L), durationMs = durationMs.coerceAtLeast(0L))
    }

    fun setVolume(volume: Float) {
        _state.value = _state.value.copy(volume = volume.coerceIn(0f, 1f))
    }

    fun setSpatialMode(mode: SpatialMode) {
        _state.value = _state.value.copy(spatialMode = mode)
    }

    fun updateHeadPose(pose: HeadPose, smoothingAlpha: Float = 0.35f) {
        val prev = _state.value.headPose
        _state.value = _state.value.copy(headPose = prev.smoothToward(pose, smoothingAlpha))
    }

    fun updateOutputSpec(spec: AudioOutputSpec) {
        _state.value = _state.value.copy(outputSpec = spec)
    }

    fun reportError(message: String) {
        _state.value = _state.value.copy(isPlaying = false, isBuffering = false, lastError = message)
    }
}
