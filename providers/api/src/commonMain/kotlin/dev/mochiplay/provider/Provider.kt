package dev.mochiplay.provider

import dev.mochiplay.i18n.*

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.Serializable

data class TermsBundle(val version: String, val operator: String, val summary: String,
    val text: String, val effective: String, val original: String? = null, val privacy: String? = null)

enum class Action {
    BROWSE, DISCOVER, RADIO, VIDEO, SEARCH, SEARCH_LYRICS, SEARCH_NATURAL, SUGGEST, CREDITS,
    PLAY, SEEK, SKIP, QUEUE, REORDER_QUEUE, REPEAT, SHUFFLE, AUTOPLAY, HISTORY, PREVIEW,
    PLAYLISTS, CREATE_LIST, RENAME_LIST, DELETE_LIST, ADD_TRACK, REMOVE_TRACK, REORDER_LIST,
    EDIT_COVER, FOLDERS, COLLABORATE, INVITE, APPROVE, REACT, LEAVE, END_COLLABORATION,
    LIBRARY, SAVE, UNSAVE, SYNC, FAVORITE, UNFAVORITE, DISLIKE, UNDISLIKE, RATE, PIN,
    LYRICS, SYNC_LYRICS, TRANSLATION, ROMANIZATION, SHARE_LYRICS, CACHE_LYRICS, REPORT,
    QUALITY, STREAM_FORMAT, DOWNLOAD_QUALITY, DOWNLOAD, OFFLINE_PLAY, SPACE_AUDIO, EQ,
    NORMALIZE, CROSSFADE, AUTO_MIX, GAPLESS, VOCALS, CAST, GROUP_PLAY, SHARE,
    SIGN_IN, SWITCH_ACCOUNT, SIGN_OUT, SUBSCRIPTION, REDEEM, TRANSFER, RECOMMENDATIONS,
    REPLAY, SOCIAL, FOLLOW, BLOCK, NOTIFICATIONS, EVENTS, CREATE_STATION, EXTERNAL_LINK,
    IMPORT, PARENTAL_CONTROL, SLEEP_TIMER, ANIMATED_ART
}

enum class Reason { NOT_IMPLEMENTED, UNSUPPORTED, NOT_APPLICABLE, UNKNOWN, TERMS, AUTH, SUBSCRIPTION,
    OFFLINE, REGION, PERMISSION, DEVICE, SPACE, TEMPORARY }
data class Availability(val reason: Reason? = null, val message: String = "") {
    val enabled get() = reason == null
    val visible get() = reason !in listOf(Reason.UNSUPPORTED, Reason.NOT_IMPLEMENTED, Reason.NOT_APPLICABLE)
}
enum class Network { WIFI, CELLULAR, OFFLINE }
enum class Selection { FIXED, AUTOMATIC, MAXIMUM, EXACT }
data class Context(val track: Track? = null, val network: Network = Network.WIFI,
    val output: String? = null, val subject: MediaRef? = null)

data class Capabilities(val actions: Set<Action>, val selection: Selection = Selection.FIXED,
    val shareLimit: Int = 150, val fadeSeconds: IntRange = 1..12, val pinLimit: Int = 6,
    val disabled: Map<Action,Availability> = emptyMap()) {
    fun status(action: Action, context: Context = Context()): Availability {
        disabled[action]?.let { return it }
        if (action !in actions) return Availability(Reason.NOT_IMPLEMENTED)
        val t = context.track ?: return Availability()
        if (t.live && action in setOf(Action.SEEK, Action.SKIP, Action.DOWNLOAD, Action.REPEAT, Action.SHUFFLE, Action.QUALITY))
            return Availability(Reason.NOT_APPLICABLE, text(Res.string.audio_live_unsupported))
            if (action == Action.LYRICS && t.hasLyrics == false) return Availability(Reason.NOT_APPLICABLE, text(Res.string.audio_no_lyrics))
            if (action == Action.DOWNLOAD && t.variants.none { it.offline }) return Availability(Reason.NOT_APPLICABLE, text(Res.string.audio_no_download))
        return Availability()
    }
}

@Serializable
data class AlbumMeta(val description: String = "", val bgColor: String = "")
@Serializable
data class Collection(val ref: MediaRef, val title: String, val tracks: List<String>,
    val subtitle: String = "", val cover: String? = null, val description: String = "",
    val bgColor: String = "")
@Serializable
data class Concert(val id: String, val artist: String, val city: String, val venue: String,
    val date: String, val tracks: List<String>, val cover: String? = null)
@Serializable
data class Catalog(val tracks: List<Track> = emptyList(), val collections: List<Collection> = emptyList(),
    val events: List<Concert> = emptyList(), val banners: List<String> = emptyList(),
    val artists: Map<String,String> = emptyMap())
@Serializable
data class BrowseSnapshot(val catalog: Catalog, val library: Library, val partial: Boolean = false)
@Serializable
data class Page<T>(val items: List<T>, val next: String? = null)
@Serializable
data class LyricsData(val text: String, val translation: String? = null, val romanization: String? = null)

data class SourceState(val capabilities: Capabilities, val account: String = "", val region: String = "CN",
    val subscribed: Boolean = false, val name: String = "", val error: String? = null,
    val plan: String = "", val scenario: String = "normal", val parentalControl: Boolean = false,
    val recommendations: Boolean = true)
interface MusicProvider {
    val id: String
    val name: String
    val version: String
    val state: StateFlow<SourceState>
    fun terms(region: String, locale: String): TermsBundle
    val catalog: CatalogService? get() = null
    val playback: PlaybackService? get() = null
    val lyrics: LyricsService? get() = null
    val offline: OfflineService? get() = null
    val imports: ImportService? get() = null
    val community: CommunityService? get() = null
    val library: LibraryService? get() = null
    val account: AccountService? get() = null
    fun availability(action: Action, context: Context): Availability = state.value.capabilities.status(action, context)
    /** A consistent view of tracks and membership. A source may emit a saved view before refreshing. */
    fun browseSnapshots(language: String, refresh: Boolean, offline: Boolean): Flow<BrowseSnapshot> = flow {
        emit(BrowseSnapshot(catalog?.load() ?: Catalog(), library?.read() ?: Library()))
    }
    suspend fun disconnect() {}
}
interface CatalogService {
    suspend fun load(): Catalog
    suspend fun search(query: String, cursor: String? = null): Page<Track>
    suspend fun albumMeta(title: String, artist: String, trackIds: List<String>): AlbumMeta? = null
}
interface PlaybackService {
    val session: PlaybackSession? get() = null
    suspend fun resolve(track: Track, variant: AudioVariant?): PlayTarget
    /**
     * Optionally prepares the next deterministically known track (metadata, license, and only a
     * bounded opening portion) so switching or crossfading starts immediately without buffering the
     * whole track in memory.
     */
    suspend fun preload(track: Track, variant: AudioVariant?) {}
    /** Releases temporary stream/prefetch state for tracks not listed in [keepTrackIds]. */
    fun releasePrefetch(keepTrackIds: Set<String> = emptySet()) {}
}
fun interface LyricsService {
    suspend fun read(track: Track): LyricsData?
    suspend fun read(track: Track, language: String): LyricsData? = read(track)
}
fun interface ImportService { suspend fun add(files: List<ImportedFile>) }
/** Source authorizes access separately from streaming. File and HTTP transfers are both supported. */
fun interface OfflineService { suspend fun source(track: Track, variant: AudioVariant): String }
