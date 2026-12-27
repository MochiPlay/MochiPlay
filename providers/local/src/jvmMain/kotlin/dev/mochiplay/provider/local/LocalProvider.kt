package dev.mochiplay.provider.local

import dev.mochiplay.i18n.*
import dev.mochiplay.provider.*
import dev.mochiplay.provider.Action.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URI

private val libraryWrites = setOf(
    SAVE, UNSAVE, FAVORITE, UNFAVORITE, DISLIKE, UNDISLIKE, RATE, PIN, HISTORY,
    CREATE_LIST, RENAME_LIST, DELETE_LIST, ADD_TRACK, REMOVE_TRACK, REORDER_LIST, EDIT_COVER, FOLDERS
)

private val lyricActions = setOf(LYRICS, SYNC_LYRICS, CACHE_LYRICS, SHARE_LYRICS)

private val capabilities = Capabilities(libraryWrites + lyricActions + setOf(
    IMPORT, LIBRARY, PLAYLISTS, VIDEO, SEARCH, SEARCH_LYRICS, SUGGEST,
    PLAY, SEEK, SKIP, QUEUE, REORDER_QUEUE, REPEAT, SHUFFLE, AUTOPLAY, SLEEP_TIMER,
    OFFLINE_PLAY, STREAM_FORMAT, SHARE
))

class LocalProvider(filesDir: String) : MusicProvider {
    override val id = SOURCE
    override val name get() = text(Res.string.local_name)
    override val version = "1.0"
    override val state: StateFlow<SourceState> = MutableStateFlow(
        SourceState(capabilities, region = REGION, recommendations = false)
    )
    private val store = LocalStore(filesDir)

    override fun terms(region: String, locale: String) = TermsBundle(
        version = version, operator = text(Res.string.local_operator), effective = "2026-12-26",
        summary = text(Res.string.local_terms_summary),
        text = listOf(
            text(Res.string.local_terms_title, region, locale),
            text(Res.string.local_terms_access),
            text(Res.string.local_terms_storage),
            text(Res.string.local_terms_sharing),
            text(Res.string.local_terms_revoke)
        ).joinToString("\n\n")
    )

    override fun availability(action: Action, context: Context): Availability {
        val status = capabilities.status(action, context)
        if (!status.enabled) return status
        val track = context.track
        val ref = track?.ref ?: context.subject ?: return status
        if (ref.provider != id || ref.account.isNotEmpty() || (ref.region.isNotBlank() && ref.region != REGION)) {
            return Availability(Reason.NOT_APPLICABLE, text(Res.string.local_source_mismatch))
        }
        if (action in lyricActions && track?.hasLyrics == false) {
            return Availability(Reason.NOT_APPLICABLE, text(Res.string.local_no_lyrics))
        }
        if (action == SYNC_LYRICS && store.cached?.files?.get(ref.id)?.hasTiming() == false) {
            return Availability(Reason.NOT_APPLICABLE, text(Res.string.local_plain_lyrics))
        }
        return status
    }

    override val imports = ImportService { files ->
        if (files.isNotEmpty()) store.update { it.withImports(files) }
    }

    override val catalog: CatalogService = object : CatalogService {
        override suspend fun load() = withContext(Dispatchers.Default) { store.read().catalog() }
        override suspend fun search(query: String, cursor: String?) = withContext(Dispatchers.Default) {
            store.read().search(query, cursor)
        }
    }

    override val playback: PlaybackService = object : PlaybackService {
        override suspend fun resolve(track: Track, variant: AudioVariant?): PlayTarget = withContext(Dispatchers.IO) {
            require(variant == null || variant.id == ORIGINAL) { text(Res.string.local_original_only) }
            val uri = URI(store.read().lookup(track).uri)
            when (uri.scheme) {
                "file" -> {
                    val file = File(uri)
                    check(file.isFile && file.canRead()) { text(Res.string.local_unreadable) }
                }
                "content" -> Unit // Android's playback adapter opens the granted URI.
                else -> error(text(Res.string.local_invalid_item))
            }
            PlayTarget.File(uri.toString())
        }
    }

    override val lyrics = LyricsService { track ->
        store.read().lookup(track).lyrics?.let { LyricsData(it) }
    }

    override val library: LibraryService = object : LibraryService {
        override suspend fun read() = store.read().library
        override suspend fun update(action: Action, library: Library): Library {
            require(action in libraryWrites) { text(Res.string.local_action_unsupported) }
            require(library.pins.size <= capabilities.pinLimit) { text(Res.string.local_pin_limit) }
            return store.update { it.copy(library = library) }.library
        }
    }

    override suspend fun disconnect() = store.clear()
}
