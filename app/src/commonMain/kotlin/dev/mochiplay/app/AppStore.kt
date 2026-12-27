package dev.mochiplay.app

import androidx.compose.runtime.*
import dev.mochiplay.app.offline.Downloads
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
    private var sleepJob: Job? = null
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
                notifications.tryEmit(null)
                if (consent) {
                    val terms = terms
                    if (!terms.isApplicable() || terms.version != readPref("terms")) refreshSession()
                    else reload()
                }
            }
        }
    }
    private val prefix get() = "${provider.id}/${source.account}/${source.region}/"
    var consent by mutableStateOf(false); private set
    var catalog by mutableStateOf(Catalog()); private set
    val tracks get() = catalog.tracks
    var library by mutableStateOf(Library()); private set
    var community by mutableStateOf(Community()); private set
    var loading by mutableStateOf(false); private set
    var problem by mutableStateOf<String?>(null); private set
    var playback by mutableStateOf(PlaybackState()); private set
    var lyrics by mutableStateOf<LyricsData?>(null); private set
    var seekSerial by mutableLongStateOf(0); private set
    var queue by mutableStateOf<List<Track>>(emptyList()); private set
    var queueIndex by mutableIntStateOf(-1); private set
    val current get() = queue.getOrNull(queueIndex)
    var shuffle by mutableStateOf(false); private set
    var autoplay by mutableStateOf(false); private set
    var repeatMode by mutableIntStateOf(0); private set
    private var ordered = emptyList<Track>()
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
    var autoDownload by mutableStateOf(false)
    var saveFavorites by mutableStateOf(true)
    var downloadPinned by mutableStateOf(false)
    var wifiQuality by mutableStateOf(Quality.HIGH)
    var mobileQuality by mutableStateOf(Quality.EFFICIENT)
    var downloadQuality by mutableStateOf(Quality.HIGH)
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
    init { refreshSession() }

    fun readPref(key: String) = prefs.get(prefix + key)
    fun writePref(key: String, value: String) = prefs.set(prefix + key, value)
    fun track(id: String) = tracks.firstOrNull { it.id == id }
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
        if (consent) rememberPlayback()
        generation++
        jobs.cancel(); jobs = SupervisorJob(scope.coroutineContext.job)
        session.onTransport = {}; session.stop()
        downloads.unbind()
        val savedVolume = prefs.get("volume")?.toFloatOrNull()?.coerceIn(0f, 1f) ?: 1f
        session = provider.playback?.session ?: platform.player
        session.volume(savedVolume)
        source = provider.state.value
        catalog = Catalog(); library = Library(); community = Community(); lyrics = null
        pendingDownloads = emptyList()
        problem = null; loading = false; notifications.tryEmit(null); sleepTarget = ""; sharingOutput = false
        queue = emptyList(); ordered = emptyList(); queueIndex = -1; seekSerial++; chosen = null
        shuffle = false; repeatMode = 0; autoplay = false; playback = PlaybackState(volume = savedVolume)
        consent = terms.let { it.isApplicable() && readPref("terms") == it.version }
        resetNavigation(tabs.first())
        if (!consent) return
        wifiRequired = readPref("wifiOnly") != "false"
        autoDownload = readPref("autoDownload").toBoolean(); downloadPinned = readPref("downloadPinned").toBoolean()
        saveFavorites = readPref("saveFavorites") != "false"
        wifiQuality = preference("wifi", Quality.HIGH); mobileQuality = preference("mobile", Quality.EFFICIENT)
        downloadQuality = preference("download", Quality.HIGH)
        downloads.setNetwork(network, wifiOnly); downloads.bind(provider)
        val thisGeneration = generation
        session.onTransport = { event -> scope.launch {
            if (thisGeneration == generation) when (event) {
                Transport.NEXT -> next(); Transport.PREVIOUS -> previous(); Transport.ENDED -> advance(true)
            }
        } }
        runAction { session.state.collect { s ->
            if (s.ref != null && s.ref == current?.ref) {
                playback = if (can(Action.STREAM_FORMAT, current)) s else s.copy(format = null)
                s.error?.let { if (problem != it) toast(it) }
            }
        } }
        runAction { provider.state.collect { s ->
            if (s.account != source.account || s.region != source.region || readPref("terms") != provider.terms(s.region,language).version) {
                refreshSession()
            } else {
                source = s
                if (!can(Action.STREAM_FORMAT)) playback = playback.copy(format = null)
                if (tab !in tabs) resetNavigation(tabs.first())
            }
        } }
        provider.community?.let { service -> runAction { service.state.collect { community = it } } }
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
        scope.launch { runCatching { provider.disconnect() }.onFailure { toast(text(Res.string.app_cleanup_error, it.message ?: text(Res.string.app_failed))) } }
    }
    fun reload(restore: Boolean = false) {
        if (!consent) return
        loading = true; problem = null
        runAction {
            val requestGeneration = generation
            try {
                val (data, personal) = withContext(Dispatchers.Default) {
                    (provider.catalog?.load() ?: Catalog()) to (provider.library?.read() ?: Library())
                }
                catalog = data; library = personal
                if (restore) {
                    val ids = readPref("queue")?.let { Json.decodeFromString<List<String>>(it) }.orEmpty()
                    val items = ids.mapNotNull(::track)
                    val i = (readPref("index")?.toIntOrNull() ?: 0).coerceIn(0,items.lastIndex.coerceAtLeast(0))
                    if (items.isNotEmpty() && can(Action.PLAY,items[i])) {
                        queue = items; ordered = items; queueIndex = i
                        load(items[i], readPref("position")?.toLongOrNull() ?: 0L, false)
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { problem = e.message ?: text(Res.string.app_library_error) }
            finally { if (requestGeneration == generation) loading = false }
        }
    }
    fun rememberPlayback() {
        if (!consent) return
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
        writePref("autoDownload",autoDownload.toString()); writePref("downloadPinned",downloadPinned.toString())
        writePref("saveFavorites", saveFavorites.toString())
        writePref("wifi",wifiQuality.name); writePref("mobile",mobileQuality.name); writePref("download",downloadQuality.name)
    }
    fun updateNetwork(network: Network) { this.network = network; downloads.setNetwork(network,wifiOnly) }
    fun setWifiOnly(enabled: Boolean) { wifiRequired = enabled; writePref("wifiOnly",enabled.toString()); downloads.setNetwork(network,enabled) }
    private fun preference(key: String, default: Quality) = Quality.entries.find { it.name == readPref(key) } ?: default
    private fun preferred(t: Track, quality: Quality, offline: Boolean): AudioVariant? {
        val variants = t.variants.filter { if (offline) it.offline else it.stream }
        val selected = readPref("${if (offline) "download" else network.name}:${t.id}")
        return variants.find { it.id == selected } ?: variants.find { it.format.quality == quality }
            ?: variants.firstOrNull()
    }
    fun selectVariant(variant: AudioVariant) {
        val t = current ?: return
        if (!checkAccess(Action.QUALITY,t) || !variant.stream || variant !in t.variants) return
        if (network == Network.OFFLINE) return toast(text(Res.string.app_offline_quality))
        writePref("${network.name}:${t.id}",variant.id)
        load(t,playback.positionMs,playback.playing,variant)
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
    private fun load(t: Track, start: Long = 0, play: Boolean = true, explicit: AudioVariant? = null) {
        loadJob?.cancel(); lyrics = null; chosen = null; seekSerial++
        val p = provider
        val local = if (can(Action.OFFLINE_PLAY,t)) downloads.file(t) else null
        session.pause()
        playback = PlaybackState(t.ref,start,t.durationMs,buffering = true,volume = playback.volume)
        loadJob = runAction {
            try {
                val fromDisk = local?.takeIf { explicit == null && (network == Network.OFFLINE || page == PageId.DOWNLOADS || source.scenario == "offline") }
                if (fromDisk == null && network == Network.OFFLINE && p.imports == null) error(text(Res.string.app_no_copy))
                val variant = fromDisk?.second ?: explicit ?: if (can(Action.QUALITY,t)) preferred(t,if (network == Network.CELLULAR) mobileQuality else wifiQuality,false) else null
                val target = fromDisk?.first ?: withContext(Dispatchers.Default) { p.playback?.resolve(t,variant) } ?: error(text(Res.string.app_play_error))
                currentCoroutineContext().ensureActive()
                chosen = variant
                session.load(PlayRequest(t,target,variant,start,play))
                if (play && can(Action.HISTORY)) update(Action.HISTORY) { lib -> lib.copy(history = (listOf(t.id) + lib.history.filterNot { it == t.id }).take(100)) }
                if (can(Action.LYRICS,t)) lyrics = withContext(Dispatchers.Default) { p.lyrics?.read(t) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { playback = playback.copy(buffering = false, error = e.message); throw e }
        }
    }
    fun toggle() {
        val t = current ?: return
        if (playback.playing) { session.pause(); rememberPlayback() }
        else if (checkAccess(Action.PLAY,t)) {
            if (playback.ended || playback.error != null) load(t) else session.play()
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
    fun seek(ms: Long) { if (can(Action.SEEK,current)) { seekSerial++; session.seek(ms.coerceIn(0,playback.durationMs.coerceAtLeast(0))) } }
    fun volume(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        prefs.set("volume", clamped.toString())
        playback = playback.copy(volume = clamped)
        session.volume(clamped)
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
        if (queue.isEmpty()) { session.stop(); queueIndex = -1; showPlayer = false }
        else if (active) playIndex(index.coerceAtMost(queue.lastIndex))
    }
    fun clearQueue() { current?.let { edited(listOf(it)); queueIndex = 0; autoplay = false } }
    fun clearHistory() = update(Action.HISTORY) { it.copy(history = emptyList()) }
    fun update(action: Action, change: (Library) -> Library) = writeLibrary(action, change)

    internal fun writeLibrary(action: Action, change: (Library) -> Library, afterSave: () -> Unit = {}) {
        if (!checkAccess(action)) return
        val service = provider.library ?: return
        runAction {
            lock.withLock {
                if (!checkAccess(action)) return@runAction
                val candidate = change(library)
                library = withContext(Dispatchers.Default) { service.update(action, candidate) }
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
            provider.account?.perform(action,value)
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
        rememberPlayback(); scope.cancel(); downloads.close(); session.release()
        if (session !== platform.player) platform.player.release()
    }
}
