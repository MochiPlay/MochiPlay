@file:OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)

package dev.mochiplay.provider.applemusic

import dev.mochiplay.applemusic.internal.http.AmRequest
import dev.mochiplay.applemusic.internal.platform.AmIOException
import dev.mochiplay.applemusic.internal.platform.amFileToUri
import dev.mochiplay.applemusic.internal.platform.AmFile
import dev.mochiplay.applemusic.internal.platform.amCurrentTimeMillis
import dev.mochiplay.applemusic.internal.platform.amLocalTimezoneOffsetMs
import dev.mochiplay.applemusic.internal.platform.amLogError
import dev.mochiplay.applemusic.internal.platform.ConcurrentMap
import dev.mochiplay.applemusic.internal.platform.AmByteArrayInputStream
import dev.mochiplay.applemusic.internal.platform.AmInputStream
import dev.mochiplay.applemusic.internal.http.createDefaultAmHttpClient
import io.ktor.http.Url
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi

import dev.mochiplay.applemusic.account.AMPTokens
import dev.mochiplay.applemusic.account.AdiWindowsProfile
import dev.mochiplay.applemusic.account.AccountStore
import dev.mochiplay.applemusic.account.DEFAULT_STOREFRONT
import dev.mochiplay.applemusic.account.EstablishWindowsSessionOptions
import dev.mochiplay.applemusic.account.STORE_BAG_URL
import dev.mochiplay.applemusic.account.SignInRateLimitRetry
import dev.mochiplay.applemusic.account.StorageCodec
import dev.mochiplay.applemusic.account.WindowsGSALoginResult
import dev.mochiplay.applemusic.account.WindowsSessionBundle
import dev.mochiplay.applemusic.account.WindowsStoreClientOptions
import dev.mochiplay.applemusic.account.WindowsStoreRuntime
import dev.mochiplay.applemusic.account.WindowsStoreSession
import dev.mochiplay.applemusic.account.isLegacyWindowsUserAgent
import dev.mochiplay.applemusic.account.regionFromStorefront
import dev.mochiplay.applemusic.account.toStoreSession
import dev.mochiplay.applemusic.amcore.AmCoreClient
import dev.mochiplay.applemusic.amcore.AmCoreManager
import dev.mochiplay.applemusic.amcore.storeBackedAmCoreClient
import dev.mochiplay.applemusic.ampapi.AmpClient
import dev.mochiplay.applemusic.ampapi.AmpConfig
import dev.mochiplay.applemusic.ampapi.DeveloperTokenCache
import dev.mochiplay.applemusic.ampapi.scrapeWebDeveloperToken
import dev.mochiplay.applemusic.amhelper.HelperStreamBody
import dev.mochiplay.applemusic.amhelper.HelperStreamEntry
import dev.mochiplay.applemusic.amhelper.LoopbackStreamServer
import dev.mochiplay.applemusic.ampapi.LyricsOptions
import dev.mochiplay.applemusic.ampapi.SearchOptions
import dev.mochiplay.applemusic.ampapi.browse.BrowseClient
import dev.mochiplay.applemusic.ampapi.browse.BrowseItem
import dev.mochiplay.applemusic.ampapi.browse.ChartsOptions
import dev.mochiplay.applemusic.ampapi.browse.DetailOptions
import dev.mochiplay.applemusic.ampapi.browse.ItemKind
import dev.mochiplay.applemusic.ampapi.browse.ListenNowOptions
import dev.mochiplay.applemusic.ampapi.browse.charts
import dev.mochiplay.applemusic.ampapi.browse.listenNow
import dev.mochiplay.applemusic.ampapi.browse.richAlbum
import dev.mochiplay.applemusic.ampapi.browse.richPlaylist
import dev.mochiplay.applemusic.ampapi.library.ItemsOptions
import dev.mochiplay.applemusic.ampapi.library.Kind as LibKind
import dev.mochiplay.applemusic.ampapi.library.LibraryClient
import dev.mochiplay.applemusic.ampapi.library.LibraryItem
import dev.mochiplay.applemusic.ampapi.library.addFavorite
import dev.mochiplay.applemusic.ampapi.library.addPlaylistTracks
import dev.mochiplay.applemusic.ampapi.library.addToLibrary
import dev.mochiplay.applemusic.ampapi.library.createPlaylist
import dev.mochiplay.applemusic.ampapi.library.deletePlaylist
import dev.mochiplay.applemusic.ampapi.library.itemFromResource
import dev.mochiplay.applemusic.ampapi.library.removeFavorite
import dev.mochiplay.applemusic.ampapi.library.removePlaylistTracks
import dev.mochiplay.applemusic.ampapi.library.renamePlaylist
import dev.mochiplay.applemusic.ampapi.search
import dev.mochiplay.applemusic.ampapi.songLyrics
import dev.mochiplay.applemusic.ampapi.songsMetadataBatch
import dev.mochiplay.applemusic.amsdk.AmSdkData
import dev.mochiplay.applemusic.amsdk.DataConfig
import dev.mochiplay.applemusic.amsdk.Song
import dev.mochiplay.applemusic.cdnhttp.CoverPolicy
import dev.mochiplay.applemusic.cdnhttp.SegmentedDownloader
import dev.mochiplay.applemusic.download.DownloadTarget
import dev.mochiplay.applemusic.download.MediaDownloader
import dev.mochiplay.applemusic.fairplay.FairPlayDispatchRequest
import dev.mochiplay.applemusic.fairplay.FairPlayErrorCode
import dev.mochiplay.applemusic.fairplay.FairPlayException
import dev.mochiplay.applemusic.fairplay.BuildIdentity
import dev.mochiplay.applemusic.fairplay.InMemoryFairPlayLeaseStore
import dev.mochiplay.applemusic.fairplay.StoreFairPlayClient
import dev.mochiplay.applemusic.internal.crypto.AmEncoding
import dev.mochiplay.applemusic.internal.http.AmHttpClient
import dev.mochiplay.applemusic.internal.http.CookieJar
import dev.mochiplay.applemusic.lyrics.FileSidecarReader
import dev.mochiplay.applemusic.playback.AudioHints
import dev.mochiplay.applemusic.playback.PlaybackScope
import dev.mochiplay.applemusic.playback.QualityTier
import dev.mochiplay.provider.AccountService
import dev.mochiplay.provider.Action
import dev.mochiplay.i18n.Res
import dev.mochiplay.i18n.apple_lossless_unavailable
import dev.mochiplay.i18n.text
import dev.mochiplay.provider.AudioFormat
import dev.mochiplay.provider.AudioVariant
import dev.mochiplay.provider.Availability
import dev.mochiplay.provider.Capabilities
import dev.mochiplay.provider.BrowseSnapshot
import dev.mochiplay.provider.Catalog
import dev.mochiplay.provider.CatalogService
import dev.mochiplay.provider.Collection
import dev.mochiplay.provider.Context
import dev.mochiplay.provider.Kind
import dev.mochiplay.provider.Library
import dev.mochiplay.provider.LibraryService
import dev.mochiplay.provider.AlbumMeta
import dev.mochiplay.provider.LyricsData
import dev.mochiplay.provider.LyricsService
import dev.mochiplay.provider.MediaRef
import dev.mochiplay.provider.MusicProvider
import dev.mochiplay.provider.OfflineService
import dev.mochiplay.provider.Page
import dev.mochiplay.provider.PlayTarget
import dev.mochiplay.provider.PlaybackService
import dev.mochiplay.provider.Playlist
import dev.mochiplay.provider.Quality
import dev.mochiplay.provider.Reason
import dev.mochiplay.provider.Selection
import dev.mochiplay.provider.SignInSession
import dev.mochiplay.provider.SourceState
import dev.mochiplay.provider.Spatial
import dev.mochiplay.provider.TermsBundle
import dev.mochiplay.provider.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Apple Music [MusicProvider] backed by [AmCoreManager], [AmSdkData], [BrowseClient],
 * [LibraryClient], [MediaDownloader], and [LoopbackStreamServer].
 *
 * Protected full-length playback delegates to the host-registered [AmCoreClient.fairPlay] engine;
 * when unconfigured, catalog browsing, search, lyrics, and previews remain operational and
 * protected resolution fails cleanly with [FairPlayErrorCode.NOT_CONFIGURED].
 */
class AppleMusicProvider(
    val filesDir: String,
    val manager: AmCoreManager = AmCoreManager(),
    private val coverPolicy: CoverPolicy = CoverPolicy(),
    private val loopbackServer: LoopbackStreamServer = LoopbackStreamServer(),
    override val id: String = PROVIDER_ID,
    override val name: String = "Apple Music",
    override val version: String = "0.1.0",
    private val http: AmHttpClient = createDefaultAmHttpClient(),
) : MusicProvider {
    private class LiveAccount(
        @Volatile var record: StoredAppleAccount,
        val runtime: WindowsStoreRuntime,
        @Volatile var storeSession: WindowsStoreSession,
        val fairPlayClient: StoreFairPlayClient,
        val client: AmCoreClient,
        val refreshMutex: Mutex = Mutex(),
        val profileFetchStarted: AtomicBoolean = AtomicBoolean(false),
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val vault = AppleAccountVault(AmFile(filesDir, "applemusic/vault"))
    private val clearMedia = ClearMediaCache(http, AmFile(filesDir, "applemusic/clear-cache"))
    private val streamServer = AppleMusicStreamServer(http, loopbackServer, AmFile(filesDir, "applemusic/clear-cache"))
    private val previewEntriesLock = dev.mochiplay.applemusic.internal.platform.AmLock()
    private val previewEntries = LinkedHashMap<String, String>()
    private val developerTokens = DeveloperTokenCache { scrapeWebDeveloperToken(http) }
    private val accountsLock = Mutex()
    @Volatile private var accountsLoaded = false
    private val liveAccounts = ConcurrentMap<String, LiveAccount>()
    internal var loginKit: AppleLoginKit = AppleLoginKit()
    private val previewCache = ConcurrentMap<String, String>()
    private val browseCache = BrowseCache(AmFile(filesDir, "applemusic/browse-v1"))
    private val browseLock = Mutex()
    private val libraryLock = Mutex()
    private var libraryRevision = 0L
    private val accountSnapshot = ConcurrentMap<String, String>()
    @Volatile private var cachedLibrary: Library = Library()
    @Volatile private var lastLibraryAccountId: String = ""
    @Volatile private var lastLibraryLoadedAtMs: Long = 0L
    private val _state = MutableStateFlow(buildState())
    override val state: StateFlow<SourceState> = _state.asStateFlow()

    init {
        signInLog.fine("event=ready provider=applemusic")
        // Restore persisted Store sessions and register the ported FairPlay/Classic engines
        // without doing any network I/O. Restored clients refresh tokens lazily on first use.
        scope.launch {
            try {
                ensureAccountsLoaded()
                refreshState()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // A damaged vault must never prevent the provider from starting.
            }
        }
    }

    private fun accountStateDir(accountId: String): AmFile {
        val folder = AmFile(
            filesDir,
            "applemusic/runtime/" + AmEncoding.toHex(accountId.encodeToByteArray()),
        )
        folder.mkdirs()
        return folder
    }

    private fun cookieJarFrom(record: StoredAppleAccount): CookieJar {
        val jar = CookieJar()
        if (record.cookies.isEmpty()) return jar
        try {
            jar.importCookies(
                record.cookies.map {
                    CookieJar.Cookie(
                        name = it.name,
                        value = it.value,
                        domain = it.domain,
                        path = it.path,
                        hostOnly = it.hostOnly,
                        secure = it.secure,
                        expiresAtMs = it.expiresAtMs,
                        httpOnly = it.httpOnly,
                    )
                },
            )
        } catch (_: Exception) {
            // A stale cookie can be discarded; the session is re-established from the password token.
        }
        return jar
    }

    private fun cookieRecords(jar: CookieJar?): List<StoredCookie> =
        jar?.export().orEmpty().map {
            StoredCookie(
                name = it.name,
                value = it.value,
                domain = it.domain,
                path = it.path,
                hostOnly = it.hostOnly,
                secure = it.secure,
                expiresAtMs = it.expiresAtMs,
                httpOnly = it.httpOnly,
            )
        }

    private fun windowsSessionFrom(record: StoredAppleAccount, jar: CookieJar): WindowsStoreSession =
        WindowsStoreSession(
            guid = record.guid,
            userAgent = record.userAgent,
            machineId = record.machineId,
            storefront = record.storefront,
            dsid = record.dsid.ifBlank { record.accountId },
            passwordToken = record.passwordToken,
            cookies = jar,
            account = emptyMap(),
            apiToken = record.apiToken,
            mediaUserToken = record.mediaUserToken,
            apiTokenExpiresAt = record.apiTokenExpiresAt,
            mediaUserTokenAcquiredAt = record.mediaUserTokenAcquiredAt,
        )

    /**
     * Rebuilds the authenticated Store runtime, AMP client and ported FairPlay/Classic engines
     * for one persisted account and registers it with the provider's [AmCoreManager].
     */
    private suspend fun registerLiveAccount(record: StoredAppleAccount, makeActive: Boolean) {
        val storeProfile = AdiWindowsProfile.fromDeviceProfile(record.storeProfile)
        val effectiveUserAgent = record.userAgent.takeIf { it.isNotBlank() && !isLegacyWindowsUserAgent(it) }
            ?: storeProfile.userAgent()
        val runtime = WindowsStoreRuntime(
            http,
            storeProfile,
            WindowsStoreClientOptions(
                userAgent = effectiveUserAgent,
                bagUrl = STORE_BAG_URL,
                protocol = "store",
            ),
        )
        val jar = cookieJarFrom(record)
        val storeSession = windowsSessionFrom(record, jar)
        val region = record.region.ifBlank { regionFromStorefront(record.storefront) }.ifBlank { "us" }.lowercase()
        lateinit var live: LiveAccount
        val amp = AmpClient(
            AmpConfig(
                http = http,
                developerToken = record.apiToken.ifBlank { developerTokens.current().orEmpty() },
                mediaUserToken = record.mediaUserToken,
                storefront = region,
                refreshDeveloperToken = {
                    if (live.storeSession.passwordToken.isNotBlank()) {
                        refreshAmpTokens(live).apiToken.ifBlank { developerTokens.forceRefresh() }
                    } else {
                        developerTokens.forceRefresh()
                    }
                },
                refreshUserToken = { refreshAmpTokens(live).mediaUserToken },
            ),
        )
        val fairPlayClient = StoreFairPlayClient(
            runtime = runtime,
            session = storeSession,
            stateDir = accountStateDir(record.accountId).absolutePath,
            leaseStore = InMemoryFairPlayLeaseStore(),
        )
        val commonSession = storeSession.toStoreSession(
            accountId = record.accountId,
            displayName = record.displayName.ifBlank { record.email },
            profile = record.storeProfile,
            tokens = AMPTokens(
                apiToken = record.apiToken,
                mediaUserToken = record.mediaUserToken,
                apiTokenExpiresAt = record.apiTokenExpiresAt,
                acquiredAt = record.mediaUserTokenAcquiredAt,
            ),
        )
        // storeBackedAmCoreClient installs the ported FairPlay engine and playback port into
        // client.fairPlay and the Store-backed Classic asset port into client.classic.
        val client = storeBackedAmCoreClient(
            accountId = record.accountId,
            storefront = region,
            amp = amp,
            client = fairPlayClient,
            leaseStore = InMemoryFairPlayLeaseStore(),
        )
        live = LiveAccount(record, runtime, storeSession, fairPlayClient, client)
        liveAccounts[record.accountId] = live
        manager.registerAccount(commonSession, client, makeActive = makeActive)
    }

    /** Lazily refreshes AMP tokens when AmpClient sees an expired/empty/rejected token. */
    private suspend fun refreshAmpTokens(live: LiveAccount): AMPTokens = live.refreshMutex.withLock {
        val runtime = live.runtime
        val current = live.storeSession
        val tokens = runtime.acquireAmpTokens(current)
        if (tokens.mediaUserToken.isBlank()) {
            throw dev.mochiplay.applemusic.account.WindowsAuthException("auth: Apple Music media user token was not issued")
        }
        val updatedSession = WindowsStoreSession(
            guid = current.guid,
            userAgent = current.userAgent,
            machineId = current.machineId,
            storefront = current.storefront,
            dsid = current.dsid,
            passwordToken = current.passwordToken,
            cookies = current.cookies,
            account = current.account,
            apiToken = tokens.apiToken,
            mediaUserToken = tokens.mediaUserToken,
            apiTokenExpiresAt = tokens.apiTokenExpiresAt,
            mediaUserTokenAcquiredAt = tokens.acquiredAt,
        )
        live.storeSession = updatedSession
        val updatedRecord = live.record.copy(
            apiToken = tokens.apiToken,
            mediaUserToken = tokens.mediaUserToken,
            apiTokenExpiresAt = tokens.apiTokenExpiresAt,
            mediaUserTokenAcquiredAt = tokens.acquiredAt,
            cookies = cookieRecords(current.cookies),
        )
        live.record = updatedRecord
        try {
            vault.save(updatedRecord)
        } catch (_: Exception) {
            // A cache write failure must not invalidate a freshly issued token.
        }
        tokens
    }

    /** Lazily fetches the real Apple Music social profile name on the first online request. */
    private fun scheduleProfileNameRefresh(accountId: String) {
        val live = liveAccounts[accountId] ?: return
        val existing = live.record.displayName.trim()
        if (existing.isNotEmpty() && !existing.equals(live.record.email.trim(), ignoreCase = true)) return
        if (live.client.amp.mediaUserToken.isBlank()) return
        if (!live.profileFetchStarted.compareAndSet(false, true)) return
        scope.launch {
            try {
                val doc = live.client.amp.doJson("/v1/me/social/profile")
                val name = doc["data"]?.jsonArray?.firstOrNull()?.jsonObject
                    ?.get("attributes")?.jsonObject
                    ?.get("name")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (name.isNotEmpty() && name != live.record.displayName) {
                    val updated = live.record.copy(displayName = name)
                    live.record = updated
                    try { vault.save(updated) } catch (_: Exception) { /* best effort */ }
                    refreshState()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                live.profileFetchStarted.store(false)
            }
        }
    }

    private suspend fun ensureAccountsLoaded() {
        if (accountsLoaded) return
        accountsLock.withLock {
            if (accountsLoaded) return@withLock
            val preferred = try { vault.activeAccountId() } catch (_: Exception) { "" }
            val records = try { vault.list() } catch (_: Exception) { emptyList() }
            for (record in records) {
                if (liveAccounts.containsKey(record.accountId)) continue
                try {
                    registerLiveAccount(record, makeActive = preferred.isNotEmpty() && record.accountId == preferred)
                } catch (_: Exception) {
                    // Skip a record whose ADI state is corrupt; other accounts remain usable.
                }
            }
            if (preferred.isNotEmpty() && liveAccounts.containsKey(preferred)) {
                manager.switchActive(preferred)
            }
            accountsLoaded = true
        }
    }

    /**
     * Runs the complete Apple ID sign-in using the Android Store protocol (`dt:66`):
     * provision a Store ADI device, authenticate through `authenticateAccount` (with optional
     * interactive 2FA), acquire ARM/AMP tokens, register the ported FairPlay/Classic engines and
     * persist the resulting session.
     */
    private fun buildPendingBundle(record: StoredAppleAccount): WindowsSessionBundle? {
        if (isLegacyWindowsUserAgent(record.userAgent)) return null
        val storeProfile = try { AdiWindowsProfile.fromDeviceProfile(record.storeProfile) } catch (_: Exception) { return null }
        val jar = cookieJarFrom(record)
        val effectiveUserAgent = record.userAgent.ifBlank { storeProfile.userAgent() }
        val effectiveGuid = record.guid.takeIf { it.isNotBlank() && !it.contains('.') }
            ?: storeProfile.metadata.storeGuid.ifBlank { storeProfile.metadata.guid }
        val storeSession = windowsSessionFrom(
            record.copy(guid = effectiveGuid, userAgent = effectiveUserAgent),
            jar,
        )
        val storeClient = WindowsStoreRuntime(
            http,
            storeProfile,
            WindowsStoreClientOptions(
                userAgent = effectiveUserAgent,
                bagUrl = STORE_BAG_URL,
                protocol = "store",
            ),
        )
        val dsid = record.dsid.ifBlank { record.accountId }
        val gsa = WindowsGSALoginResult(emptyMap(), record.email, dsid, "")
        return WindowsSessionBundle(storeProfile, storeProfile, storeClient, storeSession, gsa)
    }

    internal suspend fun completeInteractiveSignIn(
        email: String,
        password: String,
        verification: AppleVerification,
    ): StoredAppleAccount = withContext(SignInRateLimitRetry()) {
        signInLog.fine("stage=prepare")
        ensureAccountsLoaded()
        val androidId = vault.deviceAndroidId()
        // Reuse this device's provisioned ADI profiles when the same Apple ID signs in again,
        // so re-authentication does not register a new device with Apple every time.
        val existing = try {
            vault.list().firstOrNull {
                it.email.equals(email, ignoreCase = true) && it.storeProfile.state != null
            }
        } catch (_: Exception) {
            null
        }
        val reusedPending = try {
            vault.loadPending(email)?.let(::buildPendingBundle)
        } catch (_: Exception) {
            null
        }
        val bundle: WindowsSessionBundle
        val storeProfile: dev.mochiplay.applemusic.account.WindowsAdiProfile
        if (reusedPending != null) {
            signInLog.fine("stage=reuse_pending_session")
            bundle = reusedPending
            storeProfile = reusedPending.storeProfile
        } else {
            val reusedStore = existing?.let {
                try { AdiWindowsProfile.fromDeviceProfile(it.storeProfile) } catch (_: Exception) { null }
            }
            val identity = BuildIdentity(androidId, "", "store")
            storeProfile = reusedStore ?: run {
                signInLog.fine("stage=device_setup")
                loginKit.provisionStore(http, identity, DEFAULT_STOREFRONT)
            }
            signInLog.fine("stage=authenticate")
            bundle = loginKit.establishInteractive(
                http, EstablishWindowsSessionOptions(storeProfile = storeProfile, email = email, password = password),
                verification, existing?.windowsProfile,
            )
            // Cache the authenticated Store session before music_access so a failed token
            // exchange can retry without forcing password and 2FA verification again.
            val pendingSession = bundle.storeSession
            val pendingAccountId = bundle.gsa.dsid.ifBlank { pendingSession.dsid }
            val pendingStoreProfile = (storeProfile as? AdiWindowsProfile)?.toDeviceProfile()
            if (pendingAccountId.isNotBlank() && pendingSession.passwordToken.isNotBlank() && pendingStoreProfile != null) {
                val pendingWindowsProfile = (bundle.windowsProfile as? AdiWindowsProfile)
                    ?.takeIf { it !== storeProfile }
                    ?.toDeviceProfile()
                val pendingRecord = StoredAppleAccount(
                    accountId = pendingAccountId,
                    email = email,
                    displayName = email,
                    storefront = pendingSession.storefront,
                    region = regionFromStorefront(pendingSession.storefront).ifBlank { "us" }.lowercase(),
                    storeProfile = pendingStoreProfile,
                    windowsProfile = pendingWindowsProfile,
                    guid = pendingSession.guid,
                    userAgent = pendingSession.userAgent,
                    machineId = pendingSession.machineId,
                    dsid = pendingSession.dsid.ifBlank { pendingAccountId },
                    passwordToken = pendingSession.passwordToken,
                    cookies = cookieRecords(pendingSession.cookies),
                )
                try {
                    vault.savePending(pendingRecord)
                    signInLog.fine("stage=pending_session_cached")
                } catch (_: Exception) {
                    // Best-effort cache; never fail sign-in if the pending marker cannot be written.
                }
            }
        }
        signInLog.fine("stage=music_access")
        val tokens = loginKit.acquireTokens(bundle)
        if (tokens.mediaUserToken.isBlank()) {
            throw dev.mochiplay.applemusic.account.WindowsAuthException("auth: Apple Music media user token was not issued for this account")
        }
        val session = bundle.storeSession
        val accountId = bundle.gsa.dsid.ifBlank { session.dsid }
        if (accountId.isBlank()) throw dev.mochiplay.applemusic.account.WindowsAuthException("auth: account identifier is missing")
        val region = regionFromStorefront(session.storefront).ifBlank { "us" }.lowercase()
        val windowsRecord = (bundle.windowsProfile as? AdiWindowsProfile)
            ?.takeIf { it !== storeProfile }
            ?.toDeviceProfile()
        val savedStoreProfile = (storeProfile as? AdiWindowsProfile)?.toDeviceProfile()
            ?: throw dev.mochiplay.applemusic.account.WindowsAuthException("auth: store device profile is missing")
        val record = StoredAppleAccount(
            accountId = accountId,
            email = email,
            displayName = email,
            storefront = session.storefront,
            region = region,
            storeProfile = savedStoreProfile,
            windowsProfile = windowsRecord,
            guid = session.guid,
            userAgent = session.userAgent,
            machineId = session.machineId,
            dsid = session.dsid.ifBlank { accountId },
            passwordToken = session.passwordToken,
            cookies = cookieRecords(session.cookies),
            apiToken = tokens.apiToken,
            mediaUserToken = tokens.mediaUserToken,
            apiTokenExpiresAt = tokens.apiTokenExpiresAt,
            mediaUserTokenAcquiredAt = tokens.acquiredAt,
        )
        signInLog.fine("stage=save_account")
        vault.save(record)
        vault.removePending(email)
        liveAccounts.remove(accountId)?.let { old ->
            streamServer.clearAccount(accountId)
            runCatching { manager.removeAccount(accountId) }
            old.client.close()
        }
        signInLog.fine("stage=activate_account")
        registerLiveAccount(record, makeActive = true)
        vault.setActive(accountId)
        refreshState()
        record
    }

    override fun terms(region: String, locale: String): TermsBundle {
        val isCn = region.equals("CN", ignoreCase = true) || locale.startsWith("zh-CN", ignoreCase = true)
        val originalUrl = if (isCn) {
            "https://www.apple.com/legal/internet-services/itunes/cn/terms.html"
        } else {
            "https://www.apple.com/legal/internet-services/itunes/us/terms.html"
        }
        val privacyUrl = "https://www.apple.com/legal/privacy/data/en/apple-music/"
        return TermsBundle(
            version = version,
            operator = "Apple Inc.",
            summary = if (isCn) {
                "使用 Apple Music 需要有效的账号授权与适用地区的 Apple 媒体服务条款。"
            } else {
                "Apple Music requires an authorized account and acceptance of Apple Media Services Terms."
            },
            text = if (isCn) {
                "Apple Music 目录浏览、曲库同步、歌词与受保护音频播放依赖已授权的 Apple 账号及平台运行时。" +
                    "断开此来源不会取消订阅或删除云端资料库。"
            } else {
                "Apple Music catalog browsing, library sync, lyrics, and protected playback require an authorized " +
                    "Apple account and platform runtime. Disconnecting this source does not cancel your subscription " +
                    "or delete cloud library data."
            },
            effective = "2026-09-14",
            original = originalUrl,
            privacy = privacyUrl,
        )
    }

    override fun availability(action: Action, context: Context): Availability {
        val current = state.value
        val track = context.track
        if (action == Action.PLAY && track != null && track.preview && !previewCache[track.id].isNullOrBlank()) {
            return Availability()
        }
        return current.capabilities.status(action, context)
    }

    override fun browseSnapshots(language: String, refresh: Boolean, offline: Boolean) = flow {
        ensureAccountsLoaded()
        val client = manager.activeClient()
        if (client == null) {
            emit(BrowseSnapshot(Catalog(), Library()))
            return@flow
        }
        // Preview URLs are deliberately not persisted. Preview-only sessions need a live fetch.
        val key = BrowseCache.Key(client.accountId, client.storefront, language, version)
        val cacheable = client.fairPlay.isReady && client.amp.mediaUserToken.isNotBlank()
        browseLock.withLock {
            val cached = if (cacheable && (!refresh || offline)) libraryLock.withLock {
                if (manager.activeClient() !== client) return@flow
                browseCache.read(key)?.also { rememberLibrary(client, it.snapshot.library, it.fetchedAt) }
            } else null
            if (cached != null) emit(cached.snapshot)
            if (offline) {
                if (cached == null) emit(BrowseSnapshot(Catalog(), Library()))
                return@flow
            }
            val result = fetchBrowse(client, if (cacheable) key else null) { partial ->
                if (!refresh && cached == null && manager.activeClient() === client) emit(partial)
            }
            if (manager.activeClient() === client) emit(result)
        }
    }

    private fun rememberLibrary(client: AmCoreClient, value: Library, time: Long) {
        cachedLibrary = value
        lastLibraryAccountId = client.accountId
        lastLibraryLoadedAtMs = time
        libraryRevision++
    }

    private suspend fun fetchBrowse(
        client: AmCoreClient,
        cacheKey: BrowseCache.Key? = null,
        onPreview: suspend (BrowseSnapshot) -> Unit = {},
    ): BrowseSnapshot = coroutineScope {
        val revision = libraryLock.withLock { libraryRevision }
        scheduleProfileNameRefresh(client.accountId)
        val drmReady = client.fairPlay.isReady
        val tracks = linkedMapOf<String, Track>()
        val collections = mutableListOf<Collection>()
        val seenCollectionIds = mutableSetOf<String>()
        val artists = linkedMapOf<String, String>()
        val browse = BrowseClient(client.amp)
        val tzOffset = run {
            val offsetMs = amLocalTimezoneOffsetMs(amCurrentTimeMillis())
            val sign = if (offsetMs >= 0) "+" else "-"
            val totalMinutes = kotlin.math.abs(offsetMs) / 60_000
            "$sign${(totalMinutes / 60).toString().padStart(2, '0')}:${(totalMinutes % 60).toString().padStart(2, '0')}"
        }

        suspend fun recordTrack(track: Track, previewUrl: String = "", traits: List<String> = emptyList()) {
            val existing = tracks[track.id]
            val shouldReplace = existing == null ||
                (existing.cover.isNullOrBlank() && !track.cover.isNullOrBlank()) ||
                (existing.variants.size < track.variants.size) ||
                (existing.hasLyrics == null && track.hasLyrics != null)
            if (shouldReplace) {
                tracks[track.id] = track
            }
            if (previewUrl.isNotBlank()) previewCache[track.id] = previewUrl
            if (traits.isNotEmpty()) {
                client.hints.record(client.storefront, track.id, audioHintsFromTraits(traits))
            }
        }

        fun addCollection(collection: Collection) {
            if (collection.ref.id.isBlank() || collection.tracks.isEmpty()) return
            if (!seenCollectionIds.add("${collection.ref.kind}:${collection.ref.id}")) return
            collections.add(collection)
        }

        val (listenNowPage, chartsPage, libraryJob) = run {
            val recDeferred = async {
                if (client.amp.mediaUserToken.isBlank()) null
                else runCatching {
                    browse.listenNow(ListenNowOptions(timezone = tzOffset, language = client.amp.language))
                }.getOrNull()
            }
            val chartsDeferred = async {
                runCatching {
                    browse.charts(ChartsOptions(limit = 25, language = client.amp.language), client.storefront)
                }.getOrNull()
            }
            val libDeferred = async {
                if (client.amp.mediaUserToken.isBlank()) null
                else runCatching { fetchLibrarySnapshot(client, drmReady) }
                    .onFailure { e ->
                        if (e is CancellationException) throw e
                        amLogError("fetchLibrarySnapshot failed: ${e::class.simpleName}: ${e.message}")
                    }
                    .getOrNull()
            }
            Triple(recDeferred.await(), chartsDeferred.await(), libDeferred)
        }

        val featuredPlaylistCandidates = mutableListOf<BrowseItem>()
        val featuredAlbumCandidates = mutableListOf<BrowseItem>()
        val chartTracks = mutableListOf<Track>()

        val pages = listOfNotNull(
            chartsPage?.let { it to true },
            listenNowPage?.let { it to false },
        )
        for ((page, isChartPage) in pages) {
            for (section in page.sections) {
                val sectionSongIds = mutableListOf<String>()
                val sectionVideoIds = mutableListOf<String>()
                for (item in section.items) {
                    when (item.kind) {
                        ItemKind.SONG, ItemKind.VIDEO -> {
                            val track = item.toTrack(client.accountId, client.storefront, drmReady)
                            recordTrack(track, item.resource?.previewUrl.orEmpty(), item.audioTraits)
                            if (item.kind == ItemKind.VIDEO) {
                                sectionVideoIds.add(track.id)
                            } else {
                                sectionSongIds.add(track.id)
                                if (isChartPage) chartTracks.add(track)
                            }
                        }
                        ItemKind.STATION -> {
                            val stationTrack = item.toTrack(client.accountId, client.storefront, drmReady)
                            recordTrack(stationTrack)
                        }
                        ItemKind.ARTIST -> {
                            if (item.title.isNotBlank() && item.imageUrl.isNotBlank()) {
                                artists[item.title] = coverPolicy.resolveUrl(item.imageUrl)
                            }
                        }
                        ItemKind.PLAYLIST -> {
                            val plId = item.catalogId.ifBlank { item.id }
                            if (plId.isNotBlank() && featuredPlaylistCandidates.none { (it.catalogId.ifBlank { it.id }) == plId }) {
                                featuredPlaylistCandidates.add(item)
                            }
                        }
                        ItemKind.ALBUM -> {
                            val albId = item.catalogId.ifBlank { item.id }
                            if (albId.isNotBlank() && featuredAlbumCandidates.none { (it.catalogId.ifBlank { it.id }) == albId }) {
                                featuredAlbumCandidates.add(item)
                            }
                        }
                        else -> Unit
                    }
                }
                if (sectionSongIds.isNotEmpty()) {
                    val ns = if (isChartPage) "chart" else ""
                    val colId = section.id.ifBlank { section.title }
                    addCollection(
                        Collection(
                            ref = MediaRef(
                                provider = this@AppleMusicProvider.id,
                                id = colId,
                                kind = Kind.PLAYLIST,
                                account = client.accountId,
                                region = client.storefront.uppercase(),
                                namespace = ns,
                            ),
                            title = section.title,
                            tracks = sectionSongIds,
                            subtitle = section.subtitle.ifBlank { section.kicker },
                            cover = sectionSongIds.firstNotNullOfOrNull { tracks[it]?.cover },
                        ),
                    )
                } else if (sectionVideoIds.isNotEmpty() && !isChartPage) {
                    val colId = section.id.ifBlank { section.title }
                    addCollection(
                        Collection(
                            ref = MediaRef(
                                provider = this@AppleMusicProvider.id,
                                id = colId,
                                kind = Kind.PLAYLIST,
                                account = client.accountId,
                                region = client.storefront.uppercase(),
                            ),
                            title = section.title,
                            tracks = sectionVideoIds,
                            subtitle = section.subtitle.ifBlank { section.kicker },
                            cover = sectionVideoIds.firstNotNullOfOrNull { tracks[it]?.cover },
                        ),
                    )
                }
            }
        }

        if (tracks.isNotEmpty()) {
            // Let a cold start render charts before playlist expansion and library pagination finish.
            onPreview(BrowseSnapshot(Catalog(tracks.values.toList(), collections.toList(), artists = artists), Library(), partial = true))
        }
        // Resolve tracks for a bounded set of featured playlists and albums so Home
        // ("Top Picks" / "New Releases") and Discover ("Editors' Picks") render real cards.
        coroutineScope {
            val plJobs = featuredPlaylistCandidates.take(6).map { item ->
                async {
                    val plId = item.catalogId.ifBlank { item.id }
                    runCatching {
                        browse.richPlaylist(plId, DetailOptions(language = client.amp.language), client.storefront)
                    }.getOrNull()?.let { item to it }
                }
            }
            val albumJobs = featuredAlbumCandidates.take(6).map { item ->
                async {
                    val albId = item.catalogId.ifBlank { item.id }
                    runCatching {
                        browse.richAlbum(albId, DetailOptions(language = client.amp.language), client.storefront)
                    }.getOrNull()?.let { item to it }
                }
            }
            plJobs.awaitAll().filterNotNull().forEach { (item, detail) ->
                val memberIds = mutableListOf<String>()
                for (songItem in detail.tracks) {
                    val tr = songItem.toTrack(client.accountId, client.storefront, drmReady)
                    recordTrack(tr, songItem.resource?.previewUrl.orEmpty(), songItem.audioTraits)
                    memberIds.add(tr.id)
                }
                if (memberIds.isNotEmpty()) {
                    val cover = coverPolicy.resolveUrl(item.imageUrl.ifBlank { detail.playlist.imageUrl }).ifBlank {
                        memberIds.firstNotNullOfOrNull { tracks[it]?.cover }
                    }
                    addCollection(
                        Collection(
                            ref = MediaRef(
                                provider = this@AppleMusicProvider.id,
                                id = item.catalogId.ifBlank { item.id },
                                kind = Kind.PLAYLIST,
                                account = client.accountId,
                                region = client.storefront.uppercase(),
                            ),
                            title = item.title.ifBlank { detail.playlist.title },
                            tracks = memberIds,
                            subtitle = item.subtitle.ifBlank { detail.curatorName },
                            cover = cover,
                            description = item.note.ifBlank { detail.description },
                        ),
                    )
                }
            }
            albumJobs.awaitAll().filterNotNull().forEach { (item, detail) ->
                val memberIds = mutableListOf<String>()
                for (songItem in detail.tracks) {
                    val tr = songItem.toTrack(client.accountId, client.storefront, drmReady)
                    recordTrack(tr, songItem.resource?.previewUrl.orEmpty(), songItem.audioTraits)
                    memberIds.add(tr.id)
                }
                if (memberIds.isNotEmpty()) {
                    val cover = coverPolicy.resolveUrl(item.imageUrl.ifBlank { detail.album.imageUrl }).ifBlank {
                        memberIds.firstNotNullOfOrNull { tracks[it]?.cover }
                    }
                    addCollection(
                        Collection(
                            ref = MediaRef(
                                provider = this@AppleMusicProvider.id,
                                id = item.catalogId.ifBlank { item.id },
                                kind = Kind.ALBUM,
                                account = client.accountId,
                                region = client.storefront.uppercase(),
                            ),
                            title = item.title.ifBlank { detail.album.title },
                            tracks = memberIds,
                            subtitle = item.subtitle.ifBlank { detail.album.subtitle },
                            cover = cover,
                            description = item.note.ifBlank { detail.notes },
                            bgColor = detail.album.colors?.bgColor.orEmpty(),
                        ),
                    )
                }
            }
        }

        // Merge library songs/recent/favorites into catalog.tracks so AppStore resolves
        // "My Music" (Songs / Artists / Albums / Favorites / Recently Played) consistently.
        val libResult = libraryJob.await()
        val enrichedIds = mutableSetOf<String>()
        if (libResult != null) {
            for (tr in libResult.tracks) {
                recordTrack(tr)
                enrichedIds.add(tr.id)
            }
        }
        val missingCatalogIds = tracks.filterKeys { it !in enrichedIds }.toMutableMap()
        if (missingCatalogIds.isNotEmpty()) {
            enrichTracksFromCatalog(client, missingCatalogIds, drmReady)
            for ((id, tr) in missingCatalogIds) {
                tracks[id] = tr
            }
        }

        // CatalogIndex zips catalog.banners[i] directly with catalog.tracks[i], so build
        // both from the exact same tracks and place them first to prevent cover/title drift.
        val bannerTracks = mutableListOf<Track>()
        val bannerCovers = mutableListOf<String>()
        val seenBannerIds = mutableSetOf<String>()
        val bannerCandidates = buildList {
            addAll(chartTracks)
            addAll(tracks.values.filter { it.ref.kind == Kind.SONG })
        }
        for (tr in bannerCandidates) {
            if (bannerTracks.size >= 6) break
            val cover = tr.cover?.takeIf { it.isNotBlank() } ?: continue
            if (!seenBannerIds.add(tr.id)) continue
            bannerTracks.add(tr)
            bannerCovers.add(cover)
        }
        val orderedTracks = linkedMapOf<String, Track>()
        for (tr in bannerTracks) orderedTracks[tr.id] = tr
        for ((k, v) in tracks) if (!orderedTracks.containsKey(k)) orderedTracks[k] = v

        currentCoroutineContext().ensureActive()
        if (chartsPage == null && listenNowPage == null && libResult == null) throw AmIOException()
        val catalog = Catalog(
            tracks = orderedTracks.values.toList(),
            collections = collections,
            banners = bannerCovers,
            artists = artists,
        )
        libraryLock.withLock {
            if (manager.activeClient() !== client) throw CancellationException("Account changed")
            val previous = cachedLibrary.takeIf { lastLibraryAccountId == client.accountId }
            if (cacheKey != null && previous != null && (libResult == null || catalog.tracks.isEmpty() || chartsPage == null && listenNowPage == null)) {
                throw AmIOException()
            }
            val personal = if (libraryRevision != revision && previous != null) previous else libResult?.library ?: Library()
            val result = BrowseSnapshot(catalog, personal)
            if (libResult != null) rememberLibrary(client, personal, amCurrentTimeMillis())
            if (cacheKey != null && libResult != null && catalog.tracks.isNotEmpty() && (chartsPage != null || listenNowPage != null)) {
                browseCache.save(cacheKey, result)
            }
            result
        }
    }

    override val catalog: CatalogService = object : CatalogService {
        override suspend fun load(): Catalog {
            ensureAccountsLoaded()
            val client = manager.activeClient() ?: return Catalog()
            return browseLock.withLock { fetchBrowse(client).catalog }
        }

        override suspend fun search(query: String, cursor: String?): Page<Track> {
            ensureAccountsLoaded()
            val client = manager.activeClient() ?: return Page(emptyList())
            scheduleProfileNameRefresh(client.accountId)
            val offset = cursor?.toIntOrNull()?.coerceAtLeast(0) ?: 0
            val limit = 25
            val result = client.amp.search(
                term = query,
                options = SearchOptions(
                    types = listOf("songs"),
                    limit = limit,
                    offset = offset,
                    language = client.amp.language,
                ),
                storefront = client.storefront,
            )
            val tracks = result["songs"].map { res ->
                val attrs = res.attributes
                val artworkUrl = res.artworkUrl
                val previewUrl = res.previewUrl
                val traits = (attrs["audioTraits"] as? kotlinx.serialization.json.JsonArray)
                    ?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
                    .orEmpty()
                val hints = audioHintsFromTraits(traits)
                if (traits.isNotEmpty()) {
                    client.hints.record(client.storefront, res.id, hints)
                }
                val genres = (attrs["genreNames"] as? kotlinx.serialization.json.JsonArray)
                    ?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
                    .orEmpty()
                val year = (attrs["releaseDate"] as? kotlinx.serialization.json.JsonPrimitive)
                    ?.content?.take(4)?.toIntOrNull()
                val explicit = (attrs["contentRating"] as? kotlinx.serialization.json.JsonPrimitive)
                    ?.content == "explicit"
                val explicitHasLyrics = (attrs["hasLyrics"] as? kotlinx.serialization.json.JsonPrimitive)
                    ?.content?.toBooleanStrictOrNull()
                val explicitHasSynced = (attrs["hasTimeSyncedLyrics"] as? kotlinx.serialization.json.JsonPrimitive)
                    ?.content?.toBooleanStrictOrNull()
                val hasLyrics: Boolean? = when {
                    explicitHasSynced == true || explicitHasLyrics == true -> true
                    explicitHasLyrics == false && explicitHasSynced != true -> false
                    else -> null
                }
                val song = Song(
                    catalogId = res.id,
                    title = res.name,
                    artistName = res.artistName,
                    albumName = res.albumName,
                    artworkUrl = artworkUrl,
                    durationMs = res.durationInMillis,
                    previewUrl = previewUrl,
                    explicit = explicit,
                    genre = genres.firstOrNull().orEmpty(),
                    releaseYear = year,
                    hasLyrics = hasLyrics == true,
                    hints = hints,
                )
                val track = song.toTrack(
                    client.accountId,
                    client.storefront,
                    drmReady = client.fairPlay.isReady,
                    disc = res.discNumber.coerceAtLeast(1),
                    number = res.trackNumber.coerceAtLeast(1),
                    credits = res.workCredits,
                    hasLyricsOverride = hasLyrics,
                )
                if (previewUrl.isNotBlank()) previewCache[song.catalogId] = previewUrl
                track
            }
            val nextCursor = result.groups["songs"]?.next?.takeIf { it.isNotBlank() }?.let { nextUrl ->
                Regex("""(?:^|[?&])offset=(\d+)""").find(nextUrl)?.groupValues?.get(1)
                    ?: (offset + tracks.size).toString()
            }
            return Page(items = tracks, next = nextCursor)
        }

        override suspend fun albumMeta(title: String, artist: String, trackIds: List<String>): AlbumMeta? {
            ensureAccountsLoaded()
            val client = manager.activeClient() ?: return null
            val browse = BrowseClient(client.amp)
            val cleanTitle = title.trim()
            val cleanArtist = artist.trim()
            if (cleanTitle.isBlank()) return null
            val term = listOf(cleanTitle, cleanArtist).filter { it.isNotBlank() }.joinToString(" ")
            val albumId = runCatching {
                val res = client.amp.search(
                    term = term,
                    options = SearchOptions(types = listOf("albums"), limit = 5, language = client.amp.language),
                    storefront = client.storefront,
                )
                val candidates = res["albums"]
                val exact = candidates.firstOrNull {
                    it.name.equals(cleanTitle, ignoreCase = true) &&
                        (cleanArtist.isBlank() || it.artistName.equals(cleanArtist, ignoreCase = true))
                } ?: candidates.firstOrNull { it.name.equals(cleanTitle, ignoreCase = true) }
                    ?: candidates.firstOrNull()
                exact?.id
            }.getOrNull() ?: return null
            val detail = runCatching {
                browse.richAlbum(albumId, DetailOptions(language = client.amp.language), client.storefront)
            }.getOrNull() ?: return null
            val desc = detail.notes.trim().ifBlank { detail.album.note.trim() }
            val bg = detail.album.colors?.bgColor.orEmpty().trim()
            return AlbumMeta(description = desc, bgColor = bg)
        }
    }

    private data class LibrarySnapshot(val library: Library, val tracks: List<Track>)

    private suspend fun fetchAllLibraryItems(
        libClient: LibraryClient,
        kind: LibKind,
        baseOptions: ItemsOptions,
        maxItems: Int = 5_000,
    ): List<LibraryItem> {
        val pageSize = 100
        val first = libClient.items(kind, baseOptions.copy(offset = 0, limit = pageSize))
        if (!first.hasMore || first.items.size < pageSize) return first.items
        val total = first.total.coerceAtMost(maxItems)
        if (total > pageSize) {
            val offsets = generateSequence(pageSize) { it + pageSize }.takeWhile { it < total }.toList()
            val sem = Semaphore(4)
            val rest = coroutineScope {
                offsets.map { offset ->
                    async {
                        sem.withPermit {
                            libClient.items(kind, baseOptions.copy(offset = offset, limit = pageSize)).items
                        }
                    }
                }.awaitAll()
            }
            return buildList(first.items.size + rest.sumOf { it.size }) {
                addAll(first.items)
                rest.forEach { addAll(it) }
            }
        }
        return buildList {
            addAll(first.items)
            var offset = pageSize
            while (offset < maxItems) {
                val page = libClient.items(kind, baseOptions.copy(offset = offset, limit = pageSize))
                addAll(page.items)
                if (!page.hasMore || page.items.size < pageSize) break
                offset += pageSize
            }
        }
    }

    private suspend fun fetchAllPlaylistTracks(
        libClient: LibraryClient,
        playlistId: String,
        maxItems: Int = 1_000,
    ): List<LibraryItem> = buildList {
        var offset = 0
        while (offset < maxItems) {
            val page = libClient.playlistTracks(playlistId, offset = offset, limit = 100)
            addAll(page.items)
            if (!page.hasMore || page.items.size < 100) break
            offset += 100
        }
    }

    private suspend fun enrichTracksFromCatalog(
        client: AmCoreClient,
        tracksById: MutableMap<String, Track>,
        drmReady: Boolean,
    ) {
        val ids = tracksById.keys.filter { it.all(Char::isDigit) }
        if (ids.isEmpty()) return
        val sem = Semaphore(4)
        val resources = coroutineScope {
            ids.chunked(100).map { chunk ->
                async {
                    sem.withPermit {
                        runCatching { client.amp.songsMetadataBatch(chunk, client.storefront) }
                            .onFailure { e ->
                                if (e is CancellationException) throw e
                                amLogError("songsMetadataBatch(${chunk.size}) failed for ${client.storefront}: ${e::class.simpleName}: ${e.message}")
                            }
                            .getOrDefault(emptyList())
                    }
                }
            }.awaitAll().flatten()
        }
        var losslessCount = 0
        var hiResCount = 0
        for (res in resources) {
            val existing = tracksById[res.id] ?: continue
            val attrs = res.attributes
            val traits = (attrs["audioTraits"] as? kotlinx.serialization.json.JsonArray)
                ?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
                .orEmpty()
            val explicitHasLyrics = (attrs["hasLyrics"] as? kotlinx.serialization.json.JsonPrimitive)
                ?.content?.toBooleanStrictOrNull()
            val explicitHasSynced = (attrs["hasTimeSyncedLyrics"] as? kotlinx.serialization.json.JsonPrimitive)
                ?.content?.toBooleanStrictOrNull()
            val hasLyrics: Boolean? = when {
                explicitHasSynced == true || explicitHasLyrics == true -> true
                explicitHasLyrics == false && explicitHasSynced != true -> false
                else -> null
            }
            val artworkUrl = ((attrs["artwork"] as? kotlinx.serialization.json.JsonObject)
                ?.get("url") as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()
            val previewUrl = res.previewUrl
            val genres = (attrs["genreNames"] as? kotlinx.serialization.json.JsonArray)
                ?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
                .orEmpty()
            val year = (attrs["releaseDate"] as? kotlinx.serialization.json.JsonPrimitive)
                ?.content?.take(4)?.toIntOrNull()
            val explicit = (attrs["contentRating"] as? kotlinx.serialization.json.JsonPrimitive)
                ?.content == "explicit"
            val song = Song(
                catalogId = res.id,
                title = res.name.ifBlank { existing.title },
                artistName = res.artistName.ifBlank { existing.artist },
                albumName = res.albumName.ifBlank { existing.album },
                artworkUrl = artworkUrl.ifBlank { existing.cover.orEmpty() },
                durationMs = if (res.durationInMillis > 0L) res.durationInMillis else existing.durationMs,
                previewUrl = previewUrl,
                explicit = explicit || existing.explicit,
                genre = genres.firstOrNull().orEmpty().ifBlank { existing.genre },
                releaseYear = year ?: existing.year,
                hasLyrics = hasLyrics == true,
                hints = audioHintsFromTraits(traits),
            )
            val enriched = song.toTrack(
                accountId = client.accountId,
                storefront = client.storefront,
                drmReady = drmReady,
                kind = existing.ref.kind,
                disc = res.discNumber.takeIf { it > 0 } ?: existing.disc,
                number = res.trackNumber.takeIf { it > 0 } ?: existing.number,
                credits = existing.credits + res.workCredits,
                hasLyricsOverride = hasLyrics,
            )
            tracksById[res.id] = enriched
            if (enriched.variants.any { it.format.quality == Quality.HI_RES }) hiResCount++
            if (enriched.variants.any { it.format.quality == Quality.LOSSLESS }) losslessCount++
            if (previewUrl.isNotBlank()) previewCache[res.id] = previewUrl
        }
        amLogError("enrichTracksFromCatalog: requested=${ids.size} returned=${resources.size} lossless=$losslessCount hiRes=$hiResCount")
    }

    private suspend fun fetchLibrarySnapshot(client: AmCoreClient, drmReady: Boolean): LibrarySnapshot {
        val libClient = LibraryClient(client.amp)
        val collectedTracks = linkedMapOf<String, Track>()
        fun remember(item: LibraryItem): String? {
            val id = item.catalogId.ifBlank { item.id }
            if (id.isBlank()) return null
            val track = item.toTrack(client.accountId, client.storefront, drmReady)
            if (!collectedTracks.containsKey(track.id)) collectedTracks[track.id] = track
            return track.id
        }

        val (savedPages, favoriteItems, recentResources, playlistItems) = coroutineScope {
            val songsJob = async {
                fetchAllLibraryItems(libClient, LibKind.SONGS, ItemsOptions(newestFirst = true), maxItems = 5_000)
            }
            val favJob = async {
                fetchAllLibraryItems(libClient, LibKind.SONGS, ItemsOptions(favoritesOnly = true), maxItems = 1_000)
            }
            val recentJob = async {
                runCatching { libClient.recentPlayedTracks(limit = 30) }.getOrNull().orEmpty()
            }
            val listsJob = async {
                fetchAllLibraryItems(libClient, LibKind.PLAYLISTS, ItemsOptions(), maxItems = 500)
            }
            Quad(songsJob.await(), favJob.await(), recentJob.await(), listsJob.await())
        }

        val savedIds = savedPages.mapNotNull(::remember).toCollection(linkedSetOf())
        val favoriteIds = favoriteItems.mapNotNull(::remember).toCollection(linkedSetOf())
        val historyIds = recentResources.mapNotNull { res ->
            remember(itemFromResource(res))
        }.distinct()

        val playlistSem = Semaphore(4)
        val fetchedPlaylists = coroutineScope {
            playlistItems.map { pl ->
                async {
                    val items = playlistSem.withPermit {
                        fetchAllPlaylistTracks(libClient, pl.id)
                    }
                    pl to items
                }
            }.awaitAll()
        }
        val playlists = fetchedPlaylists.map { (pl, items) ->
            val trackIds = items.mapNotNull(::remember)
            Playlist(
                id = pl.id,
                title = pl.name,
                tracks = trackIds,
                description = pl.description,
                cover = coverPolicy.resolveUrl(pl.artworkUrl).ifBlank {
                    trackIds.firstNotNullOfOrNull { collectedTracks[it]?.cover }
                },
            )
        }

        enrichTracksFromCatalog(client, collectedTracks, drmReady)

        val previous = cachedLibrary.takeIf { lastLibraryAccountId == client.accountId } ?: Library()
        val merged = Library(
            saved = savedIds,
            favorites = favoriteIds,
            lists = playlists,
            history = historyIds.ifEmpty { previous.history },
            pins = previous.pins,
            pinModes = previous.pinModes,
            disliked = previous.disliked,
            ratings = previous.ratings,
            folders = previous.folders,
        )
        return LibrarySnapshot(merged, collectedTracks.values.toList())
    }

    private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    override val library: LibraryService = object : LibraryService {
        override suspend fun read(): Library {
            ensureAccountsLoaded()
            val client = manager.activeClient() ?: return Library()
            scheduleProfileNameRefresh(client.accountId)
            if (client.amp.mediaUserToken.isBlank()) return Library()
            val now = amCurrentTimeMillis()
            if (lastLibraryAccountId == client.accountId && now - lastLibraryLoadedAtMs in 0..5_000L) {
                return cachedLibrary
            }
            val snapshot = fetchLibrarySnapshot(client, drmReady = client.fairPlay.isReady)
            libraryLock.withLock { rememberLibrary(client, snapshot.library, amCurrentTimeMillis()) }
            return snapshot.library
        }

        override suspend fun update(action: Action, library: Library): Library = libraryLock.withLock {
            ensureAccountsLoaded()
            val client = manager.activeClient()
                ?: error("Sign in to Apple Music to update library")
            if (client.amp.mediaUserToken.isBlank()) error("Apple Music media user token is required")
            val prev = cachedLibrary.takeIf { lastLibraryAccountId == client.accountId } ?: Library()
            val libClient = LibraryClient(client.amp)
            when (action) {
                Action.SAVE -> (library.saved - prev.saved).forEach { libClient.addToLibrary("songs", it) }
                Action.FAVORITE -> (library.favorites - prev.favorites).forEach { libClient.addFavorite("songs", it) }
                Action.UNFAVORITE -> (prev.favorites - library.favorites).forEach { libClient.removeFavorite("songs", it) }
                Action.CREATE_LIST -> {
                    val prevIds = prev.lists.map { it.id }.toSet()
                    library.lists.filter { it.id !in prevIds }.forEach { pl ->
                        libClient.createPlaylist(pl.title, pl.description)
                    }
                }
                Action.RENAME_LIST -> {
                    val prevById = prev.lists.associateBy { it.id }
                    library.lists.forEach { pl ->
                        val old = prevById[pl.id]
                        if (old != null && old.title != pl.title) libClient.renamePlaylist(pl.id, pl.title)
                    }
                }
                Action.DELETE_LIST -> {
                    val nextIds = library.lists.map { it.id }.toSet()
                    prev.lists.filter { it.id !in nextIds }.forEach { libClient.deletePlaylist(it.id) }
                }
                Action.ADD_TRACK -> {
                    val prevById = prev.lists.associateBy { it.id }
                    library.lists.forEach { pl ->
                        val old = prevById[pl.id]?.tracks.orEmpty()
                        val added = pl.tracks.drop(old.size).ifEmpty { pl.tracks.filterNot { it in old } }
                        if (added.isNotEmpty()) libClient.addPlaylistTracks(pl.id, added)
                    }
                }
                Action.REMOVE_TRACK -> {
                    val prevById = prev.lists.associateBy { it.id }
                    library.lists.forEach { pl ->
                        val old = prevById[pl.id]?.tracks.orEmpty()
                        val removed = old.filterNot { it in pl.tracks }
                        if (removed.isNotEmpty()) libClient.removePlaylistTracks(pl.id, removed)
                    }
                }
                else -> Unit
            }
            rememberLibrary(client, library, 0L)
            browseCache.edit(client.accountId, library)
            library
        }
    }

    override val playback: PlaybackService = object : PlaybackService {
        override suspend fun resolve(track: Track, variant: AudioVariant?): PlayTarget {
            ensureAccountsLoaded()
            val client = manager.activeClient()
                ?: throw FairPlayException(FairPlayErrorCode.NOT_CONFIGURED, "No Apple Music account is active")
            val preview = previewCache[track.id]
            if (!client.fairPlay.isReady) {
                if (track.preview && !preview.isNullOrBlank()) {
                    if (variant.requiresLossless) error(text(Res.string.apple_lossless_unavailable))
                    return registerLoopbackProxy(track.id, preview)
                }
                throw FairPlayException(
                    FairPlayErrorCode.NOT_CONFIGURED,
                    "Authorized FairPlay / DRM runtime is not configured on this host",
                )
            }
            // Stream protected HLS/Classic assets lazily through LoopbackStreamServer so playback
            // starts immediately without downloading or holding the entire song in memory.
            return try {
                streamServer.resolve(client, track, variant)
            } catch (e: AppleLosslessUnavailable) {
                throw IllegalStateException(text(Res.string.apple_lossless_unavailable), e)
            }
        }

        override suspend fun preload(track: Track, variant: AudioVariant?) {
            ensureAccountsLoaded()
            val client = manager.activeClient() ?: return
            if (!client.fairPlay.isReady || track.video || track.live) return
            streamServer.preload(client, track, variant)
        }

        override fun releasePrefetch(keepTrackIds: Set<String>) {
            streamServer.releasePrefetch(keepTrackIds)
        }
    }

    override val offline = OfflineService { track, variant ->
        ensureAccountsLoaded()
        val client = manager.activeClient()
            ?: throw FairPlayException(FairPlayErrorCode.NOT_CONFIGURED, "No Apple Music account is active")
        if (client.fairPlay.isReady) {
            // Authorize/decrypt first; the app's download manager then copies this clear file
            // into its own download directory with resume/progress/index semantics.
            val clear = clearMedia.materialize(client, track, variant)
            amFileToUri(clear)
        } else {
            val previewUrl = previewCache[track.id]?.takeIf { it.isNotBlank() }
                ?: throw FairPlayException(
                    FairPlayErrorCode.NOT_CONFIGURED,
                    "Authorized FairPlay / DRM runtime is not configured for offline downloads",
                )
            val destDir = AmFile(filesDir, "applemusic/downloads").apply { mkdirs() }
            val safeId = track.id.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val dest = AmFile(destDir, "$safeId.m4a")
            val downloader = MediaDownloader(SegmentedDownloader(client.amp.config.http))
            val tier = when (variant.format.quality) {
                Quality.EFFICIENT -> QualityTier.EFFICIENT
                Quality.HIGH -> QualityTier.HIGH
                Quality.LOSSLESS -> QualityTier.LOSSLESS
                Quality.HI_RES -> QualityTier.HI_RES_LOSSLESS
                else -> QualityTier.HIGH
            }
            val result = downloader.downloadFile(
                url = previewUrl,
                target = DownloadTarget(path = dest.absolutePath, overwrite = true),
                actualQuality = tier,
                codec = variant.format.codec.orEmpty(),
            )
            amFileToUri(AmFile(result.path))
        }
    }

    override val lyrics: LyricsService = object : LyricsService {
        override suspend fun read(track: Track) = read(track, "")

        override suspend fun read(track: Track, language: String): LyricsData? {
            ensureAccountsLoaded()
            val sidecar = withContext(Dispatchers.IO) {
                FileSidecarReader.read(AmFile(filesDir, "${track.id}.ttml").path, 512 * 1024)?.decodeToString()
                    ?: FileSidecarReader.read(AmFile(filesDir, "${track.id}.lrc").path, 512 * 1024)?.decodeToString()
            }
            if (!sidecar.isNullOrBlank()) return LyricsData(text = sidecar)

            val client = manager.activeClient() ?: return null
            val sdk = AmSdkData(client.amp, DataConfig(PlaybackScope(client.accountId, client.storefront, client.amp.language)))
            return LyricsData(text = sdk.lyrics(track.id, language.ifBlank { client.amp.language }))
        }
    }

    override val account: AccountService = object : AccountService {
        override val accounts: Map<String, String>
            get() = accountSnapshot.entries.associate { it.key to it.value }

        override val supportsInteractiveSignIn: Boolean get() = true

        override suspend fun signIn(): SignInSession = AppleSignInSession(this@AppleMusicProvider::completeInteractiveSignIn)

        override suspend fun perform(action: Action, value: String) {
            ensureAccountsLoaded()
            when (action) {
                Action.SWITCH_ACCOUNT, Action.SIGN_IN -> switchActiveAccount(value)
                Action.SIGN_OUT -> signOutAccount(value)
                else -> Unit
            }
            refreshState()
        }
    }

    private suspend fun switchActiveAccount(accountId: String) {
        if (accountId.isBlank()) return
        if (manager.switchActive(accountId)) {
            if (liveAccounts.containsKey(accountId)) {
                runCatching { vault.setActive(accountId) }
            }
        }
    }

    private suspend fun signOutAccount(accountId: String) {
        val id = accountId.ifBlank { manager.activeClient()?.accountId.orEmpty() }
        if (id.isBlank()) return
        val live = liveAccounts.remove(id)
        runCatching { vault.remove(id) }
        if (live != null) {
            runCatching { manager.removeAccount(id) }
            live.client.close()
            runCatching { streamServer.clearAccount(id) }
            runCatching { clearMedia.clearAccount(id) }
            runCatching { accountStateDir(id).deleteRecursively() }
        } else {
            manager.removeAccount(id)
        }
        libraryLock.withLock {
            browseCache.clear(id)
            if (lastLibraryAccountId == id) {
                cachedLibrary = Library()
                lastLibraryAccountId = ""
                lastLibraryLoadedAtMs = 0L
                libraryRevision++
            }
        }
        val next = manager.activeClient()?.accountId.orEmpty()
        if (next.isNotEmpty() && liveAccounts.containsKey(next)) {
            runCatching { vault.setActive(next) }
        }
    }

    /** Restores persisted Store sessions and returns the local account IDs. */
    suspend fun loadPersistedAccounts(codec: StorageCodec? = null): List<String> {
        ensureAccountsLoaded()
        return liveAccounts.keys.sorted()
    }

    /** Registers a local in-memory loopback stream (useful for tests or decrypted in-memory buffers). */
    fun registerMemoryStream(id: String, bytes: ByteArray, contentType: String = "audio/mp4"): String =
        loopbackServer.register(
            HelperStreamEntry(id = id, contentType = contentType, totalBytes = bytes.size.toLong()) { start, end ->
                val safeStart = start.coerceIn(0L, bytes.size.toLong()).toInt()
                val safeEnd = (end ?: (bytes.size - 1L)).coerceIn(safeStart.toLong(), (bytes.size - 1).coerceAtLeast(0).toLong()).toInt()
                val isPartial = start > 0L || end != null
                val slice = if (bytes.isEmpty()) ByteArray(0) else bytes.copyOfRange(safeStart, safeEnd + 1)
                val range = if (isPartial && bytes.isNotEmpty()) "bytes $safeStart-$safeEnd/${bytes.size}" else null
                HelperStreamBody(
                    input = AmByteArrayInputStream(slice),
                    contentLength = slice.size.toLong(),
                    statusCode = if (isPartial && bytes.isNotEmpty()) 206 else 200,
                    contentRange = range,
                )
            },
        )

    private fun registerLoopbackProxy(trackId: String, remoteUrl: String): PlayTarget.File {
        val entryId = "preview-$trackId"
        val evicted = dev.mochiplay.applemusic.internal.platform.amSynchronized(previewEntriesLock) {
            previewEntries.remove(entryId)
            previewEntries[entryId] = remoteUrl
            buildList {
                while (previewEntries.size > 3) {
                    val eldest = previewEntries.keys.firstOrNull() ?: break
                    previewEntries.remove(eldest)
                    add(eldest)
                }
            }
        }
        evicted.forEach(loopbackServer::unregister)
        val uri = loopbackServer.register(
            HelperStreamEntry(id = entryId, contentType = "audio/mp4") { start, end ->
                val reqHeaders = if (start > 0L || end != null) {
                    val range = if (end != null) "bytes=$start-$end" else "bytes=$start-"
                    mapOf("Range" to range)
                } else {
                    emptyMap()
                }
                val resp = kotlinx.coroutines.runBlocking {
                    http.executeStream(
                        AmRequest(
                            method = "GET",
                            url = remoteUrl,
                            headers = reqHeaders,
                        ),
                    )
                }
                val contentLength = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                val contentRange = resp.header("Content-Range")
                val contentType = resp.header("Content-Type") ?: "audio/mp4"
                val chunkReader = resp.readChunk
                val stream: AmInputStream = if (chunkReader != null) {
                    object : AmInputStream() {
                        private val one = ByteArray(1)
                        override fun read(): Int = if (read(one, 0, 1) <= 0) -1 else one[0].toInt() and 0xFF
                        override fun read(b: ByteArray, off: Int, len: Int): Int =
                            if (len <= 0) 0 else chunkReader(b, off, len)
                        override fun close() = resp.close()
                    }
                } else {
                    val bodyBytes = resp.body
                    resp.close()
                    AmByteArrayInputStream(bodyBytes)
                }
                HelperStreamBody(
                    input = stream,
                    contentLength = if (contentLength >= 0L) contentLength else if (chunkReader == null) resp.body.size.toLong() else -1L,
                    statusCode = resp.statusCode,
                    contentRange = contentRange,
                    contentType = contentType,
                )
            },
        )
        return PlayTarget.File(uri)
    }

    suspend fun refreshState() {
        val active = manager.activeClient()
        val sessions = manager.accounts()
        accountSnapshot.clear()
        for ((accountId, session) in sessions) {
            val resolvedName = liveAccounts[accountId]?.record?.displayName?.trim().orEmpty()
                .ifBlank { session.displayName }
                .ifBlank { accountId }
            accountSnapshot[accountId] = resolvedName
        }
        val session = active?.let { sessions[it.accountId] }
        val activeName = active?.let { accountSnapshot[it.accountId].orEmpty() }.orEmpty()
        val storefront = session?.storefront?.ifBlank { active?.storefront }.orEmpty()
        val region = regionFromStorefront(storefront).uppercase().ifBlank { "US" }
        val drmReady = active?.fairPlay?.isReady == true
        val hasToken = !active?.amp?.mediaUserToken.isNullOrBlank()
        _state.value = buildState(
            accountId = active?.accountId.orEmpty(),
            displayName = activeName,
            region = region,
            drmReady = drmReady,
            hasToken = hasToken,
            subscribed = drmReady && hasToken,
        )
    }

    override suspend fun disconnect() {
        streamServer.close()
        loopbackServer.close()
        dev.mochiplay.applemusic.internal.platform.amSynchronized(previewEntriesLock) { previewEntries.clear() }
        for (live in liveAccounts.values) {
            runCatching { live.client.close() }
        }
        liveAccounts.clear()
        runCatching { vault.clear() }
        accountsLoaded = true
        manager.closeAll()
        accountSnapshot.clear()
        previewCache.clear()
        libraryLock.withLock {
            browseCache.clear()
            cachedLibrary = Library()
            lastLibraryAccountId = ""
            lastLibraryLoadedAtMs = 0L
            libraryRevision++
        }
        refreshState()
    }

    private fun buildState(
        accountId: String = "",
        displayName: String = "",
        region: String = "US",
        drmReady: Boolean = false,
        hasToken: Boolean = false,
        subscribed: Boolean = false,
    ): SourceState {
        val baseActions = setOf(
            Action.BROWSE,
            Action.DISCOVER,
            Action.SEARCH,
            Action.SUGGEST,
            Action.CREDITS,
            Action.PREVIEW,
            Action.PLAY,
            Action.SEEK,
            Action.SKIP,
            Action.QUEUE,
            Action.REORDER_QUEUE,
            Action.REPEAT,
            Action.SHUFFLE,
            Action.CROSSFADE,
            Action.LYRICS,
            Action.SYNC_LYRICS,
            Action.TRANSLATION,
            Action.ROMANIZATION,
            Action.RECOMMENDATIONS,
            Action.HISTORY,
            Action.SYNC,
            Action.LIBRARY,
            Action.PLAYLISTS,
            Action.CREATE_LIST,
            Action.RENAME_LIST,
            Action.DELETE_LIST,
            Action.ADD_TRACK,
            Action.REMOVE_TRACK,
            Action.SAVE,
            Action.UNSAVE,
            Action.FAVORITE,
            Action.UNFAVORITE,
            Action.QUALITY,
            Action.STREAM_FORMAT,
            Action.DOWNLOAD,
            Action.DOWNLOAD_QUALITY,
            Action.OFFLINE_PLAY,
            Action.SIGN_IN,
            Action.SWITCH_ACCOUNT,
            Action.SIGN_OUT,
        )
        val disabled = buildMap {
            if (accountId.isEmpty() || !hasToken) {
                put(Action.LYRICS, Availability(Reason.AUTH, "Sign in to Apple Music to load lyrics"))
                put(Action.TRANSLATION, Availability(Reason.AUTH, "Sign in to Apple Music to load lyrics"))
                put(Action.ROMANIZATION, Availability(Reason.AUTH, "Sign in to Apple Music to load lyrics"))
                put(Action.SAVE, Availability(Reason.AUTH, "Sign in to Apple Music to save songs"))
                put(Action.FAVORITE, Availability(Reason.AUTH, "Sign in to Apple Music to favorite songs"))
                put(Action.CREATE_LIST, Availability(Reason.AUTH, "Sign in to Apple Music to edit playlists"))
            }
            if (!drmReady) {
                put(Action.PLAY, Availability(Reason.SUBSCRIPTION, "Authorized DRM runtime not configured"))
                put(Action.CROSSFADE, Availability(Reason.SUBSCRIPTION, "Authorized DRM runtime not configured"))
                put(Action.DOWNLOAD, Availability(Reason.SUBSCRIPTION, "Authorized DRM runtime not configured"))
                put(Action.DOWNLOAD_QUALITY, Availability(Reason.SUBSCRIPTION, "Authorized DRM runtime not configured"))
                put(Action.OFFLINE_PLAY, Availability(Reason.SUBSCRIPTION, "Authorized DRM runtime not configured"))
            }
        }
        return SourceState(
            capabilities = Capabilities(
                actions = baseActions,
                selection = if (drmReady) Selection.EXACT else Selection.AUTOMATIC,
                disabled = disabled,
            ),
            account = accountId,
            region = region,
            subscribed = subscribed,
            name = if (accountId.isNotEmpty()) displayName.ifBlank { accountId } else "Apple Music",
        )
    }

    private fun audioHintsFromTraits(traits: List<String>): AudioHints = AudioHints(
        lossless = traits.any { it.equals("lossless", true) }.takeIf { traits.isNotEmpty() },
        hiResLossless = traits.any { it.equals("hi-res-lossless", true) }.takeIf { traits.isNotEmpty() },
        dolbyAtmos = traits.any { it.equals("atmos", true) }.takeIf { traits.isNotEmpty() },
        dolbyAudio = traits.any { it.equals("surround", true) }.takeIf { traits.isNotEmpty() },
    )

    private fun Quality.toTierString(): String = when (this) {
        Quality.EFFICIENT -> "efficient"
        Quality.HIGH -> "high"
        Quality.LOSSLESS -> "lossless"
        Quality.HI_RES -> "hires"
        Quality.OTHER -> "lossless"
    }

    private fun BrowseItem.toTrack(accountId: String, storefront: String, drmReady: Boolean): Track {
        val hints = audioHintsFromTraits(audioTraits)
        val kind = when (this.kind) {
            ItemKind.VIDEO -> Kind.VIDEO
            ItemKind.STATION -> Kind.STATION
            else -> Kind.SONG
        }
        val explicitHasLyrics = resource?.attributes?.let {
            (it["hasLyrics"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toBooleanStrictOrNull()
        }
        val explicitHasSynced = resource?.attributes?.let {
            (it["hasTimeSyncedLyrics"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toBooleanStrictOrNull()
        }
        val hasLyrics: Boolean? = when {
            explicitHasSynced == true || explicitHasLyrics == true -> true
            explicitHasLyrics == false && explicitHasSynced != true -> false
            else -> null
        }
        val song = Song(
            catalogId = catalogId.ifBlank { id },
            title = title,
            artistName = artists.ifBlank { subtitle },
            albumName = albumName,
            artworkUrl = imageUrl,
            durationMs = durationMs,
            previewUrl = resource?.previewUrl.orEmpty(),
            explicit = explicit,
            genre = genre,
            releaseYear = releaseDate.take(4).toIntOrNull(),
            hasLyrics = hasLyrics == true,
            hints = hints,
        )
        return song.toTrack(
            accountId = accountId,
            storefront = storefront,
            drmReady = drmReady,
            kind = kind,
            disc = resource?.discNumber?.takeIf { it > 0 } ?: 1,
            number = resource?.trackNumber?.takeIf { it > 0 } ?: 1,
            credits = resource?.workCredits.orEmpty(),
            hasLyricsOverride = hasLyrics,
        )
    }

    private fun LibraryItem.toTrack(accountId: String, storefront: String, drmReady: Boolean): Track {
        val kind = if (isVideo) Kind.VIDEO else Kind.SONG
        val song = Song(
            catalogId = catalogId.ifBlank { id },
            title = name,
            artistName = artistName,
            albumName = albumName,
            artworkUrl = artworkUrl,
            durationMs = durationMs,
            genre = genre,
            releaseYear = releaseDate.take(4).toIntOrNull(),
        )
        return song.toTrack(
            accountId = accountId,
            storefront = storefront,
            drmReady = drmReady,
            kind = kind,
            disc = discNumber.coerceAtLeast(1),
            number = trackNumber.coerceAtLeast(1),
            credits = workCredits,
            hasLyricsOverride = null,
        )
    }

    private fun Song.toTrack(
        accountId: String,
        storefront: String,
        drmReady: Boolean = false,
        kind: Kind = Kind.SONG,
        disc: Int = 1,
        number: Int = 1,
        hasLyricsOverride: Boolean? = null,
        credits: Map<String, String> = emptyMap(),
    ): Track {
        val quality = when {
            hints.hiResLossless == true -> Quality.HI_RES
            hints.lossless == true -> Quality.LOSSLESS
            else -> Quality.HIGH
        }
        val variants = buildList {
            if (hints.dolbyAtmos == true || hints.dolbyAudio == true) {
                val atmos = hints.dolbyAtmos == true
                add(
                    AudioVariant(
                        id = if (atmos) "atmos" else "dolby",
                        format = AudioFormat(
                            quality = Quality.HIGH,
                            codec = if (atmos) "E-AC-3 JOC" else "E-AC-3",
                            spatial = if (atmos) Spatial.ATMOS else Spatial.DOLBY_AUDIO,
                            digitalMaster = hints.digitalMaster,
                        ),
                        stream = true,
                        offline = true,
                    ),
                )
            }
            val defaultCodec = if (quality == Quality.HI_RES || quality == Quality.LOSSLESS) "ALAC" else "AAC"
            val defaultBitrate = if (quality == Quality.HIGH) 256_000 else null
            add(
                AudioVariant(
                    id = "default",
                    format = AudioFormat(
                        quality = quality,
                        codec = defaultCodec,
                        bitrate = defaultBitrate,
                        spatial = Spatial.STEREO,
                        digitalMaster = hints.digitalMaster,
                    ),
                    stream = true,
                    offline = manager.let { true },
                ),
            )
            if (quality == Quality.HI_RES) {
                add(
                    AudioVariant(
                        id = "lossless",
                        format = AudioFormat(quality = Quality.LOSSLESS, codec = "ALAC", spatial = Spatial.STEREO),
                        stream = true,
                        offline = true,
                    ),
                )
            }
            if (quality == Quality.LOSSLESS || quality == Quality.HI_RES) {
                add(
                    AudioVariant(
                        id = "high",
                        format = AudioFormat(quality = Quality.HIGH, codec = "AAC", bitrate = 256_000, spatial = Spatial.STEREO),
                        stream = true,
                        offline = true,
                    ),
                )
            }
        }
        return Track(
            ref = MediaRef(
                provider = this@AppleMusicProvider.id,
                id = catalogId,
                kind = kind,
                account = accountId,
                region = storefront.uppercase(),
            ),
            title = title,
            artist = artistName,
            album = albumName,
            cover = coverPolicy.resolveUrl(artworkUrl).ifBlank { null },
            durationMs = durationMs,
            variants = variants,
            explicit = explicit,
            genre = genre,
            year = releaseYear,
            disc = disc,
            number = number,
            hasLyrics = hasLyricsOverride ?: hasLyrics.takeIf { it },
            credits = credits,
            preview = !drmReady && kind == Kind.SONG && previewUrl.isNotBlank(),
        )
    }

    companion object {
        const val PROVIDER_ID = "applemusic"
    }
}
