package dev.mochiplay.provider

import dev.mochiplay.i18n.*
import org.jetbrains.compose.resources.StringResource

enum class Kind { SONG, VIDEO, STATION, EPISODE, ALBUM, ARTIST, PLAYLIST, FOLDER, EVENT, USER, GENRE }

@kotlinx.serialization.Serializable data class MediaRef(
    val provider: String, val id: String, val kind: Kind = Kind.SONG,
    val account: String = "", val region: String = "", val namespace: String = "catalog"
)

enum class Quality(private val title: StringResource) {
    EFFICIENT(Res.string.audio_efficient), HIGH(Res.string.audio_high), LOSSLESS(Res.string.audio_lossless),
    HI_RES(Res.string.audio_hires), OTHER(Res.string.audio_original);

    val label get() = text(title)
}
enum class Spatial(private val title: StringResource) {
    STEREO(Res.string.audio_stereo), SURROUND(Res.string.audio_surround), DOLBY_AUDIO(Res.string.audio_dolby), ATMOS(Res.string.audio_atmos);

    val label get() = text(title)
}

@kotlinx.serialization.Serializable data class AudioFormat(
    val quality: Quality? = null, val codec: String? = null, val sampleRate: Int? = null,
    val bitDepth: Int? = null, val bitrate: Int? = null, val channels: Int? = null,
    val spatial: Spatial? = null, val digitalMaster: Boolean? = null
)

@kotlinx.serialization.Serializable data class AudioVariant(
    val id: String, val format: AudioFormat, val stream: Boolean = true,
    val offline: Boolean = false, val bytes: Long? = null, val label: String? = null
)

@kotlinx.serialization.Serializable data class Track(
    val ref: MediaRef, val title: String, val artist: String, val album: String,
    val cover: String? = null, val durationMs: Long = 0L, val variants: List<AudioVariant> = emptyList(),
    val explicit: Boolean = false, val genre: String = "", val year: Int? = null,
    val disc: Int = 1, val number: Int = 1, val credits: Map<String,String> = emptyMap(),
    val hasLyrics: Boolean? = null, val preview: Boolean = false, val artworkVideo: String? = null
) {
    val id get() = ref.id
    val live get() = ref.kind == Kind.STATION
    val video get() = ref.kind == Kind.VIDEO
}

@kotlinx.serialization.Serializable data class ImportedFile(val uri: String, val title: String, val artist: String = "",
    val album: String = "", val cover: String? = null, val durationMs: Long = 0,
    val format: AudioFormat = AudioFormat(), val lyrics: String? = null, val video: Boolean = false)

/** Local to a playback adapter; never persist ephemeral URLs in library records. */
sealed interface PlayTarget {
    /** Format declared by the resolved rendition, not necessarily the catalog default. */
    data class File(val uri: String, val streamFormat: AudioFormat? = null) : PlayTarget
    data class Managed(val id: String) : PlayTarget
}

enum class OutputMode { STANDARD, HIFI, EXCLUSIVE }

data class PlayRequest(val track: Track, val target: PlayTarget, val variant: AudioVariant?,
    val startMs: Long = 0L, val autoplay: Boolean = true, val outputMode: OutputMode = OutputMode.HIFI)

data class PlaybackState(
    val ref: MediaRef? = null, val positionMs: Long = 0, val durationMs: Long = 0,
    val playing: Boolean = false, val buffering: Boolean = false, val ended: Boolean = false,
    val volume: Float = 1f, val rate: Float = 1f, val format: AudioFormat? = null,
    val output: AudioFormat? = null, val route: String? = null, val error: String? = null,
    // Runtime output negotiation, independent of the requested mode and the source format.
    val outputBackend: String? = null, val outputExclusive: Boolean? = null, val outputFloat: Boolean? = null,
    // PCM immediately after decoding; its container width is not the source's bit depth.
    val decoded: AudioFormat? = null, val decodedFloat: Boolean? = null
)

enum class Transport { NEXT, PREVIOUS, ENDED }
interface PlaybackSession {
    val state: kotlinx.coroutines.flow.StateFlow<PlaybackState>
    var onTransport: (Transport) -> Unit
    fun load(request: PlayRequest)
    fun play()
    fun pause()
    fun seek(positionMs: Long)
    fun volume(value: Float)
    fun stop()
    fun release()
}
