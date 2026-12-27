package dev.mochiplay.app

import dev.mochiplay.provider.*
import kotlinx.coroutines.*
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.serializer

@Serializable
internal data class DisplayScope(
    val provider: String, val account: String, val region: String, val language: String, val version: String,
)

@Serializable
internal data class DisplayKey(val scope: DisplayScope, val kind: String, val id: String, val cursor: String? = null)

internal interface DisplayStorage {
    suspend fun <T : Any> read(key: DisplayKey, codec: KSerializer<T>, persistent: Boolean): T?
    suspend fun <T : Any> write(key: DisplayKey, codec: KSerializer<T>, value: T, persistent: Boolean, valid: () -> Boolean)
    suspend fun clear(account: String?)
}

internal expect fun openDisplayStorage(filesDir: String, provider: String): DisplayStorage

/** A session owns its memory tier. Retired requests must not publish or repopulate a cleared cache. */
internal class DisplaySession(
    private val provider: MusicProvider,
    private val scope: DisplayScope,
    private val storage: DisplayStorage,
    private val offline: () -> Boolean,
    private val can: (Action, Track?) -> Boolean,
) {
    @kotlin.concurrent.Volatile private var retired = false
    fun retire() { retired = true }
    suspend fun clear(account: String?) = storage.clear(account)

    private fun current(): Boolean {
        val state = provider.state.value
        return !retired && state.account == scope.account && state.region == scope.region
    }

    suspend fun search(query: String, cursor: String?, publish: (Page<Track>) -> Unit): Page<Track>? =
        load(DisplayKey(scope, "search", query, cursor), publish, debounce = cursor == null) {
            provider.catalog?.search(query, cursor)
        }

    suspend fun album(title: String, artist: String, tracks: List<String>, publish: (AlbumMeta) -> Unit) =
        load(DisplayKey(scope, "album", title, artist), publish) {
            provider.catalog?.albumMeta(title, artist, tracks)?.takeUnless { it.description.isBlank() && it.bgColor.isBlank() }
        }

    suspend fun lyrics(track: Track, publish: (LyricsData) -> Unit) {
        if (!can(Action.LYRICS, track)) return
        load(DisplayKey(scope, "lyrics", Json.encodeToString(track.ref)), publish,
            persistent = { can(Action.CACHE_LYRICS, track) },
            allowed = { can(Action.LYRICS, track) }) {
            provider.lyrics?.read(track)?.takeIf { it.text.isNotBlank() }
        }
    }

    private suspend inline fun <reified T : Any> load(
        key: DisplayKey,
        publish: (T) -> Unit,
        debounce: Boolean = false,
        crossinline persistent: () -> Boolean = { true },
        crossinline allowed: () -> Boolean = { true },
        crossinline fetch: suspend () -> T?,
    ): T? {
        if (!current() || !allowed()) return null
        // Imported music already has an authoritative local store, including its lyrics.
        val remote = provider.imports == null
        val codec = serializer<T>()
        val cached = if (remote) storage.read(key, codec, persistent()) else null
        if (!current() || !allowed()) return null
        if (cached != null) publish(cached)
        if (remote && offline()) return cached
        if (debounce) delay(175)
        if (!current() || !allowed() || remote && offline()) return cached
        val fresh = try {
            withContext(Dispatchers.Default) { fetch() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (cached == null) throw e
            return cached
        } ?: return cached
        if (!current() || !allowed() || fresh == cached) return cached
        if (remote) {
            val disk = persistent()
            storage.write(key, codec, fresh, disk) { current() && allowed() && (!disk || persistent()) }
        }
        if (!current() || !allowed()) return cached
        publish(fresh)
        return fresh
    }
}
