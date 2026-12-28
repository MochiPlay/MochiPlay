package dev.mochiplay.app

import androidx.compose.runtime.*
import androidx.compose.ui.text.font.FontFamily
import dev.mochiplay.app.browse.CatalogIndex
import dev.mochiplay.app.offline.Downloads
import dev.mochiplay.app.player.LyricsFontStatus
import dev.mochiplay.app.player.LyricsFontStore
import dev.mochiplay.provider.*
import dev.mochiplay.i18n.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlin.time.Clock

class AppStore(val platform: Platform, val provider: MusicProvider) : Navigation() {
    private val prefs = Preferences(platform.filesDir)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var jobs = SupervisorJob(scope.coroutineContext.job)
    private val lock = Mutex()
    private var generation = 0L
    private var session: PlaybackSession = platform.player
    private var loadJob: Job? = null
    private var browseJob: Job? = null
    private val indexLock = Mutex()
    private var libraryPending = false
    private var libraryEdits = 0L
    private var sleepJob: Job? = null
    private var pendingNavigation: Job? = null
    private val notifications = MutableSharedFlow<String?>(extraBufferCapacity = 1,
        onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)
    internal val messages = notifications.asSharedFlow()
    val downloads = Downloads(platform.filesDir)
    var source by mutableStateOf(provider.state.value); private set
    var language by mutableStateOf(I18n.language); private set
    var transferring by mutableStateOf(false); private set
    val terms get() = provider.terms(source.region, language)
    var languageOverride by mutableStateOf(prefs.languageOverride()); private set
    private val languageLock = Mutex()

    fun changeLanguage(tag: String?) {
        require(tag == null || tag in I18n.languages)
        languageOverride = tag
        prefs.set("language", tag)
        refreshSystemLanguage()
    }

    fun refreshSystemLanguage() {
        scope.launch {
            languageLock.withLock {
                val target = languageOverride ?: I18n.match(systemLanguageTag())
                I18n.useLanguage(target)
                if (target == language) return@withLock
                language = target
                resetDisplaySession()
                notifications.tryEmit(null)
                if (consent) {
                    val terms = terms
                    if (!terms.isApplicable() || terms.version != readPref("terms")) refreshSession()
                    else { reload(); refreshCurrentLyrics() }
                }
            }
        }
    }
    private val prefix get() = "${provider.id}/${source.account}/${source.region}/"
    var consent by mutableStateOf(false); private set
    internal var browseRevision by mutableIntStateOf(0); private set
    internal var catalogIndex by mutableStateOf(CatalogIndex(Catalog())); private set
    val catalog get() = catalogIndex.catalog
    val tracks get() = catalog.tracks
    var library by mutableStateOf(Library()); private set
    var community by mutableStateOf(Community()); private set
    var loading by mutableStateOf(false); private set
    var problem by mutableStateOf<String?>(null); private set
    var immersiveStatusBarDark by mutableStateOf<Boolean?>(null)
    val albumMetaCache = mutableStateMapOf<String, AlbumMeta>()
    internal val displayOffline get() = network == Network.OFFLINE || source.scenario == "offline"
    internal var displaySession by mutableStateOf(newDisplaySession()); private set
    private var lyricRefresh: Job? = null

    private fun newDisplaySession() = DisplaySession(
        provider, DisplayScope(provider.id, source.account, source.region, language, provider.version),
        openDisplayStorage(platform.filesDir, provider.id), { displayOffline }, ::can,
    )

    internal fun displayContentChanged() { browseRevision++ }

    private fun resetDisplaySession(keepPlayingLyrics: Boolean = false) {
        displaySession.retire()
        lyricRefresh?.cancel()
        albumMetaCache.clear()
        if (!keepPlayingLyrics) { lyrics = null; lyricsLoadedForRef = null }
        displaySession = newDisplaySession()
    }

    internal suspend fun clearDisplayCache(account: String? = null) {
        val session = displaySession
        if (account == null || account == source.account) session.retire()
        session.clear(account)
        if (session === displaySession && (account == null || account == source.account)) {
            resetDisplaySession(keepPlayingLyrics = consent && lyrics != null)
        }
    }

    suspend fun fetchAlbumMeta(key: String, title: String, artist: String, trackIds: List<String>): AlbumMeta? {
        if (!consent) return null
        try {
            displaySession.album(title, artist, trackIds) { meta ->
                if (albumMetaCache[key] != meta) {
                    if (key !in albumMetaCache && albumMetaCache.size >= 128) albumMetaCache.remove(albumMetaCache.keys.first())
                    albumMetaCache[key] = meta
                    displayContentChanged()
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { /* Keep the album's own notes and palette on a miss. */ }
        return albumMetaCache[key]
    }

    private suspend fun loadCurrentLyrics(track: Track) {
        val session = displaySession
        try {
            session.lyrics(track) { data ->
                if (current?.ref == track.ref) {
                    lyrics = data
                    lyricsLoadedForRef = track.ref
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { /* A failed lyrics request must not interrupt playback. */ }
        if (session === displaySession && current?.ref == track.ref) lyricsLoadedForRef = track.ref
    }

    private fun refreshCurrentLyrics() {
        val track = current ?: return
        if (!consent) return
        lyricRefresh?.cancel()
        lyricRefresh = scope.launch(jobs) { loadCurrentLyrics(track) }
    }
    var playback by mutableStateOf(PlaybackState()); private set
    var lyrics by mutableStateOf<LyricsData?>(null); private set
    var lyricsLoadedForRef by mutableStateOf<MediaRef?>(null); private set
    var preferredPlayerMode by mutableStateOf(
        PlayerMode.entries.firstOrNull { it.name == prefs.get("preferredPlayerMode") } ?: PlayerMode.ART
    )
        private set

    fun rememberPlayerMode(mode: PlayerMode) {
        preferredPlayerMode = mode
        prefs.set("preferredPlayerMode", mode.name)
        playerMode = mode
    }
    var seekSerial by mutableLongStateOf(0); private set
    var queue by mutableStateOf<List<Track>>(emptyList()); private set
    var queueIndex by mutableIntStateOf(-1); private set
    val current get() = queue.getOrNull(queueIndex)
    var shuffle by mutableStateOf(false); private set
    var autoplay by mutableStateOf(false); private set
    var repeatMode by mutableIntStateOf(0); private set
    private var ordered = emptyList<Track>()
    val outputModes get() = if (session === platform.player) platform.outputModes else emptyList()
    var outputMode by mutableStateOf(OutputMode.HIFI)
        private set
    val canAdjustVolume get() = outputMode != OutputMode.EXCLUSIVE
    val canCrossfade get() = outputMode != OutputMode.EXCLUSIVE && session is CrossfadePlayback &&
        (provider.imports != null || can(Action.CROSSFADE))

    fun selectOutputMode(mode: OutputMode) {
        if (mode !in outputModes || mode == outputMode) return
        if (mode == OutputMode.EXCLUSIVE && playback.volume != 1f) return toast(text(Res.string.output_volume_required))
        (session as? CrossfadePlayback)?.finishTransition()
        saveVolume()
        outputMode = mode
        prefs.set("outputMode", mode.name)
        current?.let { load(it, playback.positionMs, resumeOnReload(), chosen) }
    }
    private var fadeEnabled by mutableStateOf(false)
    private var fadeSeconds by mutableIntStateOf(6)
    private var preloadEnabled by mutableStateOf(true)
    val crossfadeEnabled get() = canCrossfade && fadeEnabled
    val crossfadeSeconds get() = fadeSeconds
    val preloadNext get() = preloadEnabled
    private var warmed: PlayRequest? = null
    private var fadingTrackId by mutableStateOf<String?>(null)

    fun setCrossfadeEnabled(enabled: Boolean) {
        if (!canCrossfade) return
        fadeEnabled = enabled
        writePref("crossfade", enabled.toString())
        if (!enabled) (session as CrossfadePlayback).finishTransition()
    }

    fun setCrossfadeSeconds(seconds: Int) {
        fadeSeconds = seconds.coerceIn(1, 12)
        writePref("crossfadeSeconds", fadeSeconds.toString())
    }

    fun setPreloadNext(enabled: Boolean) {
        preloadEnabled = enabled
        writePref("preloadNext", enabled.toString())
    }
    var network by mutableStateOf(platform.initialNetwork); private set
    private val route by derivedStateOf { playback.route }
    private var wifiRequired by mutableStateOf(true)
    val wifiOnly get() = wifiRequired
    private var sleepTarget by mutableStateOf("")
    val sleep get() = sleepTarget
    var theme by mutableStateOf(prefs.get("theme") ?: "system")
    var themeStyle by mutableStateOf(ThemeStyle.entries.firstOrNull { it.name == prefs.get("themeStyle") } ?: ThemeStyle.MOCHI)
    var buttonStyle by mutableStateOf(ButtonStyle.entries.firstOrNull { it.name == prefs.get("buttonStyle") } ?: ButtonStyle.FILLED)
    var tabStyle by mutableStateOf(TabStyle.entries.firstOrNull { it.name == prefs.get("tabStyle") } ?: TabStyle.LABELS)
    var glassStyle by mutableStateOf(GlassStyle.entries.firstOrNull { it.name == prefs.get("glassStyle") } ?: GlassStyle.LIQUID)
    var reduceTransparency by mutableStateOf(prefs.get("reduceTransparency").toBoolean())
    val glassEnabled get() = glassStyle != GlassStyle.SOLID && !highContrast && !reduceTransparency && !reduceMotion
    var reduceMotion by mutableStateOf(prefs.get("reduceMotion").toBoolean())
    var highContrast by mutableStateOf(prefs.get("highContrast").toBoolean())
    var largeLyrics by mutableStateOf(prefs.get("largeLyrics").toBoolean())
    var lyricsFontPrompted by mutableStateOf(prefs.get("lyricsFontPrompted").toBoolean())
        private set
    var lyricsFontStatus by mutableStateOf<LyricsFontStatus>(
        if (LyricsFontStore.isInstalled(platform.filesDir)) LyricsFontStatus.Ready else LyricsFontStatus.NotDownloaded
    )
        private set
    var lyricsFontFamily by mutableStateOf<FontFamily?>(LyricsFontStore.loadFontFamily(platform.filesDir))
        private set

    fun markLyricsFontPrompted() {
        lyricsFontPrompted = true
        prefs.set("lyricsFontPrompted", "true")
    }

    fun downloadLyricsFont() {
        if (displayOffline) return toast(text(Res.string.offline_waiting_network))
        if (lyricsFontStatus is LyricsFontStatus.Downloading) return
        markLyricsFontPrompted()
        lyricsFontStatus = LyricsFontStatus.Downloading(0f)
        scope.launch {
            val result = LyricsFontStore.downloadFromApple(platform.filesDir) { progress ->
                scope.launch(Dispatchers.Main.immediate) {
                    if (lyricsFontStatus is LyricsFontStatus.Downloading) {
                        lyricsFontStatus = LyricsFontStatus.Downloading(progress)
                    }
                }
            }
            if (result.isSuccess) {
                val loaded = LyricsFontStore.loadFontFamily(platform.filesDir)
                lyricsFontFamily = loaded
                lyricsFontStatus = if (loaded != null) LyricsFontStatus.Ready else LyricsFontStatus.Failed("字体加载失败")
                if (loaded != null) notifications.tryEmit("已下载并启用 Apple SF Pro 字体")
            } else {
                lyricsFontStatus = LyricsFontStatus.Failed(result.exceptionOrNull()?.message ?: "下载失败")
                notifications.tryEmit("SF Pro 字体下载失败：${result.exceptionOrNull()?.message ?: "网络错误"}")
            }
        }
    }

    fun removeLyricsFont() {
        LyricsFontStore.delete(platform.filesDir)
        lyricsFontFamily = null
        lyricsFontStatus = LyricsFontStatus.NotDownloaded
        notifications.tryEmit("已移除本地 SF Pro 字体")
    }
    var autoDownload by mutableStateOf(false)
    var saveFavorites by mutableStateOf(true)
    var downloadPinned by mutableStateOf(false)
    var wifiQuality by mutableStateOf(Quality.HIGH)
    var mobileQuality by mutableStateOf(Quality.EFFICIENT)
    var downloadQuality by mutableStateOf(Quality.HIGH)
    var spatialAudio by mutableStateOf(true)
    var chosen by mutableStateOf<AudioVariant?>(null); private set
    var sharingOutput by mutableStateOf(false)
    // Imported files work offline without belonging to a download queue.
    val canManageDownloads get() = provider.offline != null && (can(Action.DOWNLOAD) || can(Action.OFFLINE_PLAY))
    val tabs get() = buildList {
        if (can(Action.BROWSE) || can(Action.RECOMMENDATIONS)) add(PageId.HOME)
        if (can(Action.DISCOVER)) add(PageId.DISCOVER)
        if (can(Action.RADIO)) add(PageId.RADIO)
        add(PageId.LIBRARY)
        if (can(Action.SEARCH)) add(PageId.SEARCH)
    }

    var pendingDownloads by mutableStateOf<List<Pair<Track, AudioVariant>>>(emptyList())
    init {
        refreshSession()
        // Account restoration can finish after the initial (signed-out) terms check.
        scope.launch {
            provider.state.collect { s ->
                if (s.account != source.account || s.region != source.region ||
                    consent && readPref("terms") != provider.terms(s.region, language).version) {
                    refreshSession()
                } else {
                    source = s
                    if (!can(Action.STREAM_FORMAT)) playback = playback.copy(format = null)
                    if (tab !in tabs) resetNavigation(tabs.first())
                }
            }
        }
    }

    fun readPref(key: String) = prefs.get(prefix + key)
    fun writePref(key: String, value: String) = prefs.set(prefix + key, value)
    fun track(id: String) = catalogIndex.track(id)
    fun status(action: Action, track: Track? = null): Availability {
        if (!consent) return Availability(Reason.TERMS, text(Res.string.app_accept_terms))
        if (track != null && track.ref.provider != provider.id) return Availability(Reason.NOT_APPLICABLE)
        if (source.parentalControl && track?.explicit == true && action == Action.PLAY) return Availability(Reason.PERMISSION, text(Res.string.app_restricted))
        val context = Context(track, network, route)
        val result = provider.availability(action, context)
        if (action == Action.PLAY && track != null && result.reason == Reason.OFFLINE &&
            provider.availability(Action.OFFLINE_PLAY,context).enabled && downloads.file(track) != null) return Availability()
        return result
    }
    fun can(action: Action, track: Track? = null) = status(action, track).enabled
    private fun checkAccess(action: Action, track: Track? = null): Boolean {
        val result = status(action, track)
        if (!result.enabled) toast(result.message.ifBlank { text(Res.string.app_not_supported) })
        return result.enabled
    }
    fun toast(text: String) { notifications.tryEmit(text) }
    private fun runAction(block: suspend () -> Unit) = scope.launch(jobs) {
        try { block() } catch (e: CancellationException) { throw e }
        catch (e: Exception) { toast(e.message ?: text(Res.string.app_failed)) }
    }
    internal fun refreshSession() {
        saveVolume()
        if (consent) rememberPlayback()
        generation++
        jobs.cancel(); jobs = SupervisorJob(scope.coroutineContext.job)
        session.onTransport = {}; session.stop()
        warmed = null; fadingTrackId = null
        downloads.unbind()
        val savedVolume = prefs.get("volume")?.toFloatOrNull()?.coerceIn(0f, 1f) ?: 1f
        session = provider.playback?.session ?: platform.player
        val savedMode = prefs.get("outputMode")
        outputMode = outputModes.firstOrNull { it.name == savedMode && (it != OutputMode.EXCLUSIVE || savedVolume == 1f) }
            ?: OutputMode.HIFI
        session.volume(savedVolume)
        source = provider.state.value
        browseJob = null; libraryPending = false; resetDisplaySession()
        catalogIndex = CatalogIndex(Catalog()); library = Library(); community = Community(); lyrics = null; lyricsLoadedForRef = null
        pendingDownloads = emptyList()
        problem = null; loading = false; notifications.tryEmit(null); sleepTarget = ""; sharingOutput = false
        queue = emptyList(); ordered = emptyList(); queueIndex = -1; seekSerial++; chosen = null
        shuffle = false; repeatMode = 0; autoplay = false; playback = PlaybackState(volume = savedVolume)
        consent = terms.let { it.isApplicable() && readPref("terms") == it.version }
        onRouteChanged = {
            pendingNavigation?.cancel()
            if (consent) pendingNavigation = scope.launch {
                // Coalesce rapid tab changes and keep preference file I/O out of the transition.
                delay(500)
                saveNavigation()
            }
        }
        if (consent) {
            restoreNavigation(readPref("navigation"), tabs.toSet(), tabs.first())
        } else {
            resetNavigation(tabs.first())
        }
        if (!consent) return
        wifiRequired = readPref("wifiOnly") != "false"
        autoDownload = readPref("autoDownload").toBoolean(); downloadPinned = readPref("downloadPinned").toBoolean()
        saveFavorites = readPref("saveFavorites") != "false"
        wifiQuality = preference("wifi", Quality.HIGH); mobileQuality = preference("mobile", Quality.HIGH)
        downloadQuality = preference("download", Quality.HIGH)
        spatialAudio = readPref("spatialAudio") != "false"
        downloads.setNetwork(network, wifiOnly); downloads.bind(provider)
        fadeEnabled = readPref("crossfade").toBoolean()
        fadeSeconds = readPref("crossfadeSeconds")?.toIntOrNull()?.coerceIn(1, 12) ?: 6
        preloadEnabled = readPref("preloadNext") != "false"
        (session as? CrossfadePlayback)?.let { mixer ->
            runAction { mixer.outgoingRef.collect { fadingTrackId = it?.id } }
        }
        provider.playback?.let { watchPlaybackQueue(it) }
        val thisGeneration = generation
        session.onTransport = { event -> scope.launch {
            if (thisGeneration == generation) when (event) {
                Transport.NEXT -> next()
                Transport.PREVIOUS -> previous()
                Transport.ENDED -> if (!canCrossfade || session.state.value.ref == current?.ref) advance(true)
            }
        } }
        runAction { session.state.collect { s ->
            if (s.ref != null && s.ref == current?.ref) {
                playback = if (can(Action.STREAM_FORMAT, current)) s else s.copy(format = null)
                s.error?.let { if (problem != it) toast(it) }
                if (crossfadeEnabled && s.playing && !s.buffering) {
                    val next = nextQueueIndex(queue, queueIndex, repeatMode, sleep)
                    if (next != null) {
                        val candidate = queue[next]
                        val window = fadeWindowMs(s, candidate, fadeSeconds)
                        if (s.durationMs - s.positionMs in 1L..window && can(Action.PLAY, candidate)) playIndex(next)
                    }
                }
            }
        } }
        provider.community?.let { service -> runAction { service.state.collect { community = it } } }
        runAction {
            downloads.items.map { rows -> rows.mapNotNull { row -> row.track.takeIf { row.saved != null } } }
                .distinctUntilChanged().collect { local ->
                    indexLock.withLock {
                        val current = catalogIndex
                        if (current.downloads != local) {
                            catalogIndex = withContext(Dispatchers.Default) { CatalogIndex(current.source, local) }
                            if (tracks.isNotEmpty()) { loading = false; problem = null }
                        }
                    }
                }
        }
        runAction {
            snapshotFlow { page }.drop(1).collect { destination ->
                if (destination == PageId.HOME && !displayOffline && browseJob?.isActive != true) reload()
            }
        }
        reload(restore = true)
    }
    fun accept() {
        if (!terms.isApplicable()) return
        writePref("terms", terms.version); writePref("accepted", Clock.System.now().toString())
        refreshSession()
    }
    fun revoke() {
        downloads.revoke()
        if (provider.imports != null) platform.releaseMusicAccess()
        consent = false
        prefs.removeScope(prefix)
        refreshSession()
        scope.launch {
            clearDisplayCache()
            runCatching { provider.disconnect() }.onFailure { toast(text(Res.string.app_cleanup_error, it.message ?: text(Res.string.app_failed))) }
        }
    }
    fun reload(restore: Boolean = false) {
        if (!consent) return
        browseJob?.cancel()
        val locale = language
        val editStamp = libraryEdits
        val offline = displayOffline
        loading = tracks.isEmpty(); problem = null
        libraryPending = libraryPending || restore
        browseJob = runAction {
            try {
                provider.browseSnapshots(locale, refresh = !restore && tracks.isNotEmpty(), offline = offline)
                    .flowOn(Dispatchers.Default)
                    .collect { view ->
                        if (provider.state.value.account != source.account || provider.state.value.region != source.region) return@collect
                        if (view.partial && page !in listOf(PageId.HOME, PageId.DISCOVER, PageId.RADIO)) return@collect
                        indexLock.withLock {
                            val old = catalogIndex
                            val previousLibrary = library
                            val (index, libraryChanged) = withContext(Dispatchers.Default) {
                                val next = if (view.catalog == old.source) old else CatalogIndex(view.catalog, old.downloads)
                                next to (!view.partial && view.library != previousLibrary)
                            }
                            val applyLibrary = libraryChanged && libraryEdits == editStamp
                            if (tracks.isNotEmpty() && (index !== old || applyLibrary)) browseRevision++
                            catalogIndex = index
                            if (applyLibrary) library = view.library
                            if (!view.partial && libraryPending) {
                                libraryPending = false
                                if (queue.isEmpty()) restorePlayback()
                            }
                            if (tracks.isNotEmpty()) loading = false
                        }
                    }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = e.message ?: text(Res.string.app_library_error)
                if (tracks.isEmpty()) problem = message else toast(message)
            } finally {
                if (currentCoroutineContext().isActive) loading = false
            }
        }
    }

    private fun restorePlayback() {
        val ids = readPref("queue")?.let { Json.decodeFromString<List<String>>(it) }.orEmpty()
        val savedIndex = readPref("index")?.toIntOrNull() ?: 0
        val items = catalogIndex.resolve(ids)
        if (items.isEmpty()) return
        val index = ids.take(savedIndex.coerceAtLeast(0)).count { track(it) != null }.coerceAtMost(items.lastIndex)
        if (!can(Action.PLAY, items[index])) return
        queue = items; ordered = items; queueIndex = index
        val position = if (items[index].id == ids.getOrNull(savedIndex)) readPref("position")?.toLongOrNull() else null
        load(items[index], position ?: 0L, false)
    }

    private fun saveNavigation() {
        pendingNavigation = null
        if (consent) writePref("navigation", exportNavigation())
    }

    fun rememberPlayback() {
        pendingNavigation?.let { it.cancel(); saveNavigation() }
        if (!consent || libraryPending && queue.isEmpty()) return
        writePref("queue", Json.encodeToString(queue.map { it.id })); writePref("index", queueIndex.toString())
        writePref("position", playback.positionMs.toString())
    }
    fun persistSettings() {
        prefs.set("theme",theme); prefs.set("highContrast",highContrast.toString())
        prefs.set("themeStyle", themeStyle.name)
        prefs.set("buttonStyle",buttonStyle.name); prefs.set("glassStyle",glassStyle.name)
        prefs.set("tabStyle", tabStyle.name)
        prefs.set("reduceTransparency",reduceTransparency.toString())
        prefs.set("largeLyrics",largeLyrics.toString()); prefs.set("reduceMotion",reduceMotion.toString())
        prefs.set("preferredPlayerMode", preferredPlayerMode.name)
        writePref("autoDownload",autoDownload.toString()); writePref("downloadPinned",downloadPinned.toString())
        writePref("saveFavorites", saveFavorites.toString())
        writePref("wifi",wifiQuality.name); writePref("mobile",mobileQuality.name); writePref("download",downloadQuality.name)
        writePref("spatialAudio", spatialAudio.toString())
    }
    fun setSpatialAudioEnabled(enabled: Boolean) {
        if (spatialAudio == enabled) return
        spatialAudio = enabled
        writePref("spatialAudio", enabled.toString())
        val t = current ?: return
        if (network != Network.OFFLINE && can(Action.QUALITY, t) && readPref("${network.name}:${t.id}") == null) {
            load(t, playback.positionMs, playback.playing)
        }
    }
    fun updateNetwork(network: Network) {
        val previous = this.network
        this.network = network
        downloads.setNetwork(network, wifiOnly)
        if (previous == network || !consent || provider.imports != null) return
        if (network == Network.OFFLINE) {
            if (libraryPending) reload(restore = true) else browseJob?.cancel()
        } else if (previous == Network.OFFLINE) {
            reload()
            refreshCurrentLyrics()
        }
    }
    fun setWifiOnly(enabled: Boolean) { wifiRequired = enabled; writePref("wifiOnly",enabled.toString()); downloads.setNetwork(network,enabled) }
    private fun preference(key: String, default: Quality) = Quality.entries.find { it.name == readPref(key) } ?: default
    private fun preferred(t: Track, quality: Quality, offline: Boolean): AudioVariant? {
        val variants = t.variants.filter { if (offline) it.offline else it.stream }
        val selected = readPref("${if (offline) "download" else network.name}:${t.id}")
        variants.find { it.id == selected }?.let { return it }
        if (spatialAudio) {
            variants.firstOrNull { it.format.spatial == Spatial.ATMOS }?.let { return it }
            variants.firstOrNull { it.format.spatial == Spatial.DOLBY_AUDIO }?.let { return it }
        }
        val pool = if (spatialAudio) variants else variants.filter {
            it.format.spatial != Spatial.ATMOS && it.format.spatial != Spatial.DOLBY_AUDIO
        }.ifEmpty { variants }
        return pool.find { it.format.quality == quality }
            ?: pool.filter { (it.format.quality?.ordinal ?: Int.MAX_VALUE) <= quality.ordinal }
                .maxByOrNull { it.format.quality?.ordinal ?: -1 }
            ?: pool.minByOrNull { it.format.quality?.ordinal ?: Int.MAX_VALUE }
            ?: pool.firstOrNull()
    }
    fun selectVariant(variant: AudioVariant) {
        val t = current ?: return
        if (!checkAccess(Action.QUALITY,t) || !variant.stream || variant !in t.variants) return
        if (network == Network.OFFLINE) return toast(text(Res.string.app_offline_quality))
        writePref("${network.name}:${t.id}",variant.id)
        load(t, playback.positionMs, resumeOnReload(), variant)
    }
    private data class Preload(val track: Track, val variant: AudioVariant?)

    private fun nextPreload(): Preload? {
        if (!preloadNext) return null
        val index = nextQueueIndex(queue, queueIndex, repeatMode, sleep) ?: return null
        val track = queue[index]
        if (!can(Action.PLAY, track)) return null
        if (provider.imports == null) {
            if (network == Network.OFFLINE || source.scenario == "offline") return null
            if (track.id in catalogIndex.downloadedIds && can(Action.OFFLINE_PLAY, track)) return null
        }
        val quality = if (network == Network.CELLULAR) mobileQuality else wifiQuality
        val variant = if (can(Action.QUALITY, track)) preferred(track, quality, false) else null
        return Preload(track, variant)
    }

    private fun watchPlaybackQueue(service: PlaybackService) = runAction {
        val reader = (session as? CrossfadePlayback)?.takeIf { provider.imports != null }
        val playing = derivedStateOf { playback.playing && playback.ref == current?.ref }
        snapshotFlow {
            Triple(current?.id, fadingTrackId, if (playing.value) nextPreload() else null)
        }.collectLatest { (playingId, outgoingId, next) ->
            warmed = null
            try {
                // Keep both the current track and any outgoing crossfade deck alive.
                service.releasePrefetch(setOfNotNull(playingId, outgoingId))
                if (next == null) return@collectLatest
                val target = withContext(Dispatchers.IO) {
                    service.preload(next.track, next.variant)
                    // The provider owns its stream cache. Only imported files need a platform read.
                    if (reader == null) return@withContext null
                    val file = service.resolve(next.track, next.variant) as? PlayTarget.File ?: return@withContext null
                    reader.warmStart(file)
                    file
                } ?: return@collectLatest
                warmed = PlayRequest(next.track, target, next.variant)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* Only surface failures when playback is requested. */ }
        }
    }
    fun play(track: Track, items: List<Track> = listOf(track), index: Int = items.indexOf(track)) {
        if (!checkAccess(Action.PLAY,track)) return
        val matching = items.filter { it.ref.provider == provider.id }
        queue = if (track in matching) matching else listOf(track)
        ordered = queue; shuffle = false; queueIndex = if (queue.getOrNull(index) == track) index else queue.indexOf(track)
        load(track)
    }
    fun playIndex(index: Int) {
        val t = queue.getOrNull(index) ?: return
        if (!checkAccess(Action.PLAY,t)) return
        queueIndex = index; load(t)
    }
    // During a second quality switch the old player is already paused for resolution.
    private var autoplayRequested = false
    private fun resumeOnReload() = playback.playing || (autoplayRequested && (playback.buffering || playback.error != null))
    private fun load(t: Track, start: Long = 0, play: Boolean = true, explicit: AudioVariant? = null) {
        loadJob?.cancel(); lyrics = null; lyricsLoadedForRef = null; chosen = null; seekSerial++
        autoplayRequested = play
        val p = provider
        val local = if (can(Action.OFFLINE_PLAY,t)) downloads.file(t) else null
        val mixer = session as? CrossfadePlayback
        val old = session.state.value
        val transition = crossfadeEnabled && play && start == 0L && old.ref != t.ref &&
            old.ref?.kind == Kind.SONG && t.ref.kind == Kind.SONG && old.playing && !old.buffering
        val prepared = warmed?.takeIf { preloadNext && it.track == t && explicit == null && start == 0L }
        warmed = null
        // Pin the fading-out track before loadJob suspends so watchPlaybackQueue cannot evict it.
        fadingTrackId = if (transition) old.ref?.id else null
        if (!transition) {
            if (old.ref == t.ref) session.stop() else session.pause()
        }
        playback = PlaybackState(t.ref,start,t.durationMs,buffering = true,volume = playback.volume)
        loadJob = runAction {
            try {
                // Re-query the live transport so a stale connectivity callback can never falsely block playback.
                val liveNetwork = if (source.scenario == "offline") Network.OFFLINE else platform.initialNetwork.also {
                    if (it != network) updateNetwork(it)
                }
                val selectable = liveNetwork != Network.OFFLINE && can(Action.QUALITY, t)
                val selected = explicit ?: if (selectable && local != null) {
                    val id = readPref("${liveNetwork.name}:${t.id}")
                    t.variants.find { it.stream && it.id == id }
                } else null
                // A catalog can reuse an id (e.g. "default") for AAC and lossless on different snapshots.
                val fromDisk = local?.takeIf { selected == null || (selected.id == it.second.id && selected.format == it.second.format) }
                if (fromDisk == null && liveNetwork == Network.OFFLINE && p.imports == null) error(text(Res.string.app_no_copy))
                val variant = fromDisk?.second ?: selected ?: if (can(Action.QUALITY, t)) {
                    preferred(t, if (liveNetwork == Network.CELLULAR) mobileQuality else wifiQuality, false)
                } else null
                val target = fromDisk?.first ?: prepared?.takeIf { it.variant == variant }?.target
                    ?: withContext(Dispatchers.Default) { p.playback?.resolve(t,variant) } ?: error(text(Res.string.app_play_error))
                currentCoroutineContext().ensureActive()
                val resolved = (target as? PlayTarget.File)?.streamFormat
                // Reflect the actual tier in the picker without changing the saved Hi-Res preference.
                val actual = if (resolved?.quality != null && variant != null && resolved.quality != variant.format.quality) {
                    t.variants.singleOrNull { it.stream && it.format.quality == resolved.quality &&
                        it.format.codec.equals(resolved.codec, ignoreCase = true) }
                } else null
                chosen = actual ?: variant
                val rendition = if (resolved != null) chosen?.copy(format = resolved) else chosen
                val request = PlayRequest(t, target, rendition, start, play, outputMode)
                val previous = session.state.value
                val fade = if (transition && crossfadeEnabled && previous.ref == old.ref) {
                    minOf(fadeWindowMs(previous, t, fadeSeconds), previous.durationMs - previous.positionMs)
                } else 0L
                if (fade > 0 && mixer != null) {
                    fadingTrackId = previous.ref?.id
                    mixer.crossfade(request, fade)
                } else {
                    fadingTrackId = null
                    session.load(request)
                }
                if (play && can(Action.HISTORY)) update(Action.HISTORY) { lib -> lib.copy(history = (listOf(t.id) + lib.history.filterNot { it == t.id }).take(100)) }
                loadCurrentLyrics(t)
                lyricsLoadedForRef = t.ref
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (transition) {
                    fadingTrackId = null
                    session.stop()
                }
                lyricsLoadedForRef = t.ref
                playback = playback.copy(buffering = false, error = e.message)
                throw e
            }
        }
    }
    fun toggle() {
        val t = current ?: return
        if (playback.playing) { session.pause(); rememberPlayback() }
        else if (checkAccess(Action.PLAY,t)) {
            when {
                playback.ended -> load(t)
                playback.error != null -> load(t, playback.positionMs, explicit = chosen)
                else -> session.play()
            }
        }
    }
    fun next() { if (checkAccess(Action.SKIP,current)) advance(false) }
    fun previous() {
        if (!checkAccess(Action.SKIP,current)) return
        if (playback.positionMs > 3000 || queueIndex <= 0) seek(0) else playIndex(queueIndex - 1)
    }
    private fun advance(ended: Boolean) {
        val t = current ?: return
        val next = queue.getOrNull(queueIndex+1)
        when {
            ended && (sleep == "song" || sleep == "episode" || (sleep == "album" && t.album != next?.album)) -> { session.pause(); setSleep("") }
            ended && repeatMode == 2 -> load(t)
            next != null -> playIndex(queueIndex+1)
            repeatMode == 1 -> playIndex(0)
            autoplay && can(Action.AUTOPLAY) -> tracks.firstOrNull { it !in queue && !it.live && !it.video && can(Action.PLAY,it) }?.let { queue += it; playIndex(queue.lastIndex) }
            !ended -> toast(text(Res.string.app_last_song))
        }
    }
    fun seek(ms: Long) {
        if (!can(Action.SEEK, current)) return
        val duration = playback.durationMs.takeIf { it > 0 } ?: current?.durationMs?.takeIf { it > 0 }
        seekSerial++
        session.seek(ms.coerceIn(0L, duration ?: Long.MAX_VALUE))
    }
    private var pendingVolume: Float? = null
    private var volumeSave: Job? = null

    fun volume(value: Float) {
        if (!canAdjustVolume) return
        val clamped = value.coerceIn(0f, 1f)
        playback = playback.copy(volume = clamped)
        session.volume(clamped)
        // A drag produces a stream of pointer samples; persist only the settled value.
        pendingVolume = clamped
        volumeSave?.cancel()
        volumeSave = scope.launch {
            delay(250)
            saveVolume()
        }
    }

    private fun saveVolume() {
        val value = pendingVolume ?: return
        prefs.set("volume", value.toString())
        pendingVolume = null
    }
    fun cycleRepeat() { if (can(Action.REPEAT,current)) { repeatMode = (repeatMode+1)%3; if (repeatMode>0) autoplay=false } }
    fun toggleAutoplay() { if (can(Action.AUTOPLAY)) { autoplay = !autoplay; if (autoplay) repeatMode = 0 } }
    fun toggleShuffle() {
        if (!can(Action.SHUFFLE,current) || queue.isEmpty()) return
        val t = current ?: return
        if (shuffle) { queue = ordered; queueIndex = queue.indexOf(t) }
        else { ordered = queue; queue = listOf(t) + queue.filterIndexed { i,_ -> i != queueIndex }.shuffled(); queueIndex = 0 }
        shuffle = !shuffle
    }
    private fun edited(newOrder: List<Track>) { queue = newOrder; ordered = newOrder; shuffle = false }
    fun enqueue(track: Track, next: Boolean = false) {
        if (!checkAccess(Action.QUEUE,track)) return
        if (current == null) { play(track); return }
        edited(queue.toMutableList().apply { add(if (next) queueIndex+1 else size,track) })
        toast(text(if (next) Res.string.app_play_next else Res.string.app_queued))
    }
    fun move(from: Int,to: Int) {
        if (from !in queue.indices || to !in queue.indices || !can(Action.REORDER_QUEUE)) return
        val indices = queue.indices.toMutableList().apply { add(to,removeAt(from)) }
        queueIndex = indices.indexOf(queueIndex); edited(indices.map { queue[it] })
    }
    fun remove(index: Int) {
        if (index !in queue.indices || !can(Action.QUEUE)) return
        val active = index == queueIndex
        edited(queue.filterIndexed { i,_ -> i != index })
        if (index < queueIndex) queueIndex--
        if (queue.isEmpty()) {
            loadJob?.cancel(); session.stop(); queueIndex = -1; showPlayer = false
            playback = PlaybackState(volume = playback.volume)
            lyrics = null; lyricsLoadedForRef = null
        }
        else if (active) playIndex(index.coerceAtMost(queue.lastIndex))
    }
    fun clearQueue() { current?.let { edited(listOf(it)); queueIndex = 0; autoplay = false } }
    fun clearHistory() = update(Action.HISTORY) { it.copy(history = emptyList()) }
    fun update(action: Action, change: (Library) -> Library) = writeLibrary(action, change)

    internal fun writeLibrary(action: Action, change: (Library) -> Library, afterSave: () -> Unit = {}) {
        if (!checkAccess(action)) return
        if (displayOffline && provider.imports == null && action != Action.HISTORY) {
            toast(text(Res.string.offline_waiting_network))
            return
        }
        val service = provider.library ?: return
        runAction {
            if (libraryPending) {
                browseJob?.join()
                if (libraryPending) return@runAction toast(text(Res.string.app_library_error))
            }
            lock.withLock {
                if (displayOffline && provider.imports == null && action != Action.HISTORY) return@runAction
                if (!checkAccess(action)) return@runAction
                val candidate = change(library)
                library = withContext(Dispatchers.Default) { service.update(action, candidate) }
                libraryEdits++
            }
            afterSave()
        }
    }
    fun favorite(track: Track) {
        val id = track.id
        val add = id !in library.favorites
        val save = add && saveFavorites && can(Action.SAVE, track)
        val newlySaved = save && id !in library.saved
        writeLibrary(if (add) Action.FAVORITE else Action.UNFAVORITE, { lib ->
            lib.copy(favorites = if (add) lib.favorites + id else lib.favorites - id,
                saved = if (save) lib.saved + id else lib.saved)
        }) {
            if (newlySaved && autoDownload && can(Action.DOWNLOAD, track)) download(track)
        }
    }
    fun save(track: Track) {
        val add = track.id !in library.saved
        writeLibrary(if (add) Action.SAVE else Action.UNSAVE, {
            it.copy(saved = if (add) it.saved + track.id else it.saved - track.id)
        }) {
            if (add && autoDownload && can(Action.DOWNLOAD, track)) download(track)
        }
    }
    fun pin(track: Track) {
        val add = track.id !in library.pins
        if (add && library.pins.size >= source.capabilities.pinLimit) return toast(text(Res.string.app_pin_limit))
        writeLibrary(Action.PIN, { it.copy(pins = if (add) it.pins + track.id else it.pins - track.id) }) {
            if (add && downloadPinned && can(Action.DOWNLOAD, track)) download(track)
        }
    }
    fun social(action: Action, subject: String, value: String = "") {
        if (checkAccess(action)) runAction {
            provider.community?.perform(action,subject,value)
            if (action in setOf(Action.LEAVE,Action.APPROVE,Action.END_COLLABORATION)) lock.withLock { provider.library?.read()?.let { library = it } }
        }
    }
    fun account(action: Action, value: String = "") {
        if (!checkAccess(action)) return
        runAction {
            if (action == Action.TRANSFER) {
                transferring = true
                try {
                    lock.withLock {
                        provider.account?.perform(action,value)
                        provider.library?.read()?.let { library = it }
                    }
                    toast(text(Res.string.app_transferred))
                } finally { transferring = false }
                return@runAction
            }
            val signedOut = if (action == Action.SIGN_OUT) value.ifBlank { source.account } else null
            provider.account?.perform(action,value)
            if (signedOut != null) scope.launch { clearDisplayCache(signedOut) }
            if (action == Action.REDEEM) toast(text(Res.string.app_redeemed))
            if (action == Action.RECOMMENDATIONS && value in listOf("auto","lossy","normal","offline","fail")) {
                updateNetwork(if (value == "offline") Network.OFFLINE else Network.WIFI)
                reload()
            }
        }
    }
    fun report(track: Track, text: String) = social(Action.REPORT,track.id,text)
    fun share(text: String) { platform.share(text); toast(text(Res.string.app_shared)) }
    fun importMusic(directory: Boolean = false) {
        if (!checkAccess(Action.IMPORT)) return
        val p = provider; val stamp = generation
        platform.pickMusic(directory) { files -> if (stamp == generation && files.isNotEmpty()) runAction {
            withContext(Dispatchers.Default) { p.imports?.add(files) }; reload(); toast(text(Res.string.app_imported, files.size))
        } }
    }
    private fun needsConfirmation(track: Track, variant: AudioVariant): Boolean {
        val exact = readPref("download:${track.id}")
        return if (exact != null) exact != variant.id else variant.format.quality != downloadQuality
    }
    fun downloadAll(items: List<Track>) {
        val available = items.distinctBy { it.ref }.filter { can(Action.DOWNLOAD,it) }.mapNotNull { t -> preferred(t,downloadQuality,true)?.let { t to it } }
        if (available.isEmpty()) return toast(text(Res.string.app_no_download))
        if (available.any { (track, variant) -> needsConfirmation(track, variant) }) {
            pendingDownloads = available; dialog = DialogId.DOWNLOAD
        } else {
            available.forEach { (t,v) -> downloads.enqueue(t,v) }; toast(text(Res.string.app_downloading))
        }
    }
    fun download(track: Track) {
        if (!checkAccess(Action.DOWNLOAD,track)) return
        val v = preferred(track,downloadQuality,true) ?: return toast(text(Res.string.app_no_download))
        if (needsConfirmation(track, v)) {
            pendingDownloads = emptyList(); selected = track; dialog = DialogId.DOWNLOAD; return
        }
        downloads.enqueue(track,v); toast(text(Res.string.app_downloading))
    }
    fun setSleep(value: String) {
        sleepJob?.cancel(); sleepTarget = value
        value.toLongOrNull()?.let { minutes -> sleepJob = runAction { delay(minutes*60000); session.pause(); sleepTarget = "" } }
    }
    fun close() {
        saveVolume()
        rememberPlayback(); scope.cancel(); downloads.close(); session.release()
        provider.playback?.releasePrefetch()
        if (session !== platform.player) platform.player.release()
    }
}
