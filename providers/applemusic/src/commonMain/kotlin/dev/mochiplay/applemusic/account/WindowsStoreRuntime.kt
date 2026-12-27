package dev.mochiplay.applemusic.account

import dev.mochiplay.applemusic.internal.http.createDefaultAmHttpClient
import kotlin.concurrent.Volatile
import dev.mochiplay.applemusic.internal.platform.AmLogger
import dev.mochiplay.applemusic.internal.platform.amLogger

import dev.mochiplay.applemusic.internal.http.AmHttpClient
import dev.mochiplay.applemusic.internal.http.CookieJar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Authenticated Store session produced by the Windows PET login (Go `account.StoreSession` runtime shape). */
class WindowsStoreSession(
    val guid: String = "",
    val userAgent: String = "",
    val machineId: String = "",
    val storefront: String = "",
    val dsid: String = "",
    val passwordToken: String = "",
    val cookies: CookieJar? = null,
    val account: Map<String, Any?> = emptyMap(),
    val apiToken: String = "",
    val mediaUserToken: String = "",
    val apiTokenExpiresAt: Double = 0.0,
    val mediaUserTokenAcquiredAt: Double = 0.0,
) {
    override fun toString(): String = "WindowsStoreSession(storefront=$storefront, authorized=${passwordToken.isNotEmpty()})"
}

/** Converts the runtime Windows session into the app's persisted account model (glue for AccountStore). */
fun WindowsStoreSession.toStoreSession(
    accountId: String,
    displayName: String = "",
    profile: DeviceProfile = DeviceProfile(
        storefront = storefront,
        guid = guid,
        userAgent = userAgent,
    ),
    subscription: SubscriptionStatus = SubscriptionStatus(),
    tokens: AMPTokens? = null,
): StoreSession = StoreSession(
    accountId = accountId,
    displayName = displayName,
    storefront = storefront,
    profile = profile,
    subscription = subscription,
    tokens = tokens,
)

/** Go `storeClientOptions` plus the SAP opener port used by [WindowsStoreRuntime]. */
data class WindowsStoreClientOptions(
    val userAgent: String = "",
    val bagUrl: String = "",
    val sap: WindowsSapSession? = null,
    /** Returns epoch milliseconds; null uses the system clock. */
    val nowMsFn: (() -> Long)? = null,
    val protocol: String = "",
    val sapOpener: WindowsSapOpener? = null,
)

/** Go `store.RequestOptions` (SignData/HasSignData collapsed into a nullable override). */
data class WindowsRequestOptions(
    val signData: ByteArray? = null,
    val noSign: Boolean = false,
)

/**
 * Subset of Go `account.StoreClient` required by the Windows Store/Play flows:
 * AMD + I-MD base headers, URL bag cache/flight, SAP signing, signed-actions
 * requests, GET-only transport-EOF retry with fresh signatures, clock sync and cookies.
 * (The commonMain [StoreClient] only covers MusicKit/authorsation requests.)
 */
class WindowsStoreRuntime(
    http: AmHttpClient?,
    val profile: WindowsAdiProfile,
    options: WindowsStoreClientOptions = WindowsStoreClientOptions(),
) {
    private val resolvedHttp: AmHttpClient = http ?: createDefaultAmHttpClient()
    val http: AmHttpClient = resolvedHttp
    private val nowMsFn = options.nowMsFn
    val protocol: String = options.protocol
    val bagURL: String = options.bagUrl.trim().ifEmpty { STORE_BAG_URL }
    /** Explicit opener when supplied, otherwise the concrete SAP port bound to [http]. */
    val sapOpener: WindowsSapOpener = options.sapOpener ?: sapHttpOpener(resolvedHttp)
    val guid: String = profile.metadata.guid
    val userAgent: String = options.userAgent.trim().ifEmpty { profile.userAgent() }

    var storefront: String = profile.metadata.storefront.ifEmpty { "143441" }
        private set
    var bag: Map<String, Any?>? = null
        private set
    var sap: WindowsSapSession? = options.sap
        private set

    private val bagMutex = Mutex()
    private val sapMutex = Mutex()
    private val ampMutex = Mutex()
    @Volatile
    private var ampRuntime: WindowsStoreRuntime? = null
    private val clock = StoreClock { localNowMs() }

    init {
        if (profile.profileKind != ADI_PROFILE_STORE_KIND) {
            throw WindowsAuthException("auth: StoreClient requires a store device profile")
        }
    }

    fun localNowMs(): Long = nowMsFn?.invoke() ?: nowMillis()

    /** Current time adjusted by the latest authoritative Apple server clock offset. */
    fun serverNowMs(): Long = clock.serverNowMs()

    fun setSAP(session: WindowsSapSession?) {
        sap = session
    }

    /** Adopts a pre-resolved URL bag (equivalent to assigning Go `client.bag` and refreshing the storefront). */
    fun adoptBag(bag: Map<String, Any?>?) {
        this.bag = bag
        if (bag != null) {
            val sf = storefrontFromBag(bag)
            if (sf.isNotEmpty()) storefront = sf
        }
    }

    fun syncClockFromResponse(rawUrl: String, headers: Map<String, List<String>>): Boolean =
        clock.syncClockFromResponse(rawUrl, headers)

    /** Go `StoreClient.BaseHeaders`: store headers plus fresh Store AMD/AMD-M OTP proofs. */
    suspend fun baseHeaders(): Map<String, String> {
        val sf = storefront
        val locale = if (protocol.equals("windows", true)) "en_US" else storefrontRegion(sf).first
        val headers = LinkedHashMap<String, String>()
        headers["User-Agent"] = userAgent
        headers["Content-Type"] = "application/x-apple-plist"
        headers["Accept-Language"] = locale.replace('_', '-')
        headers["X-Apple-Store-Front"] = sf
        val mid = profile.machineIdHeader()
        if (mid.isNotEmpty()) headers["X-Apple-AMD-M"] = mid
        val otp = profile.otpHeader(serverNowMs().floorDiv(1000L))
        if (otp.isNotEmpty()) headers["X-Apple-AMD"] = otp
        return headers
    }

    /** Go `BagRequestURL`. */
    fun bagRequestUrl(): String {
        if (protocol.equals("windows", ignoreCase = true) || bagURL.contains("format=json")) return bagURL
        var sf = storefront
        val profileStorefront = profile.metadata.storefront
        if (profileStorefront.isNotEmpty()) sf = profileStorefront
        val locale = storefrontRegion(sf).first
        val sep = if (bagURL.contains('?')) "&" else "?"
        return bagURL + sep + "format=json&locale=" + locale.replace('_', '-')
    }

    suspend fun loadBag(): Map<String, Any?> = loadBagWithHeaders(emptyMap())

    /** Cached URL bag loader; concurrent cold fetches are serialized and re-check the cache (single-flight). */
    suspend fun loadBagWithHeaders(extraHeaders: Map<String, String>): Map<String, Any?> {
        bag?.let { return it }
        return bagMutex.withLock {
            bag?.let { return@withLock it }
            val doc = fetchBagWithHeaders(extraHeaders)
            bag = doc
            val sf = storefrontFromBag(doc)
            if (sf.isNotEmpty()) storefront = sf
            doc
        }
    }

    private suspend fun fetchBagWithHeaders(extraHeaders: Map<String, String>): Map<String, Any?> {
        val url = bagRequestUrl()
        val headers = LinkedHashMap<String, String>()
        headers["User-Agent"] = userAgent
        headers.putAll(extraHeaders)
        val resp = try {
            WindowsSupport.doHttp(http, "GET", url, headers, null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            throw WindowsAuthException("auth: load bag: ${WindowsSupport.transportMessage(e)}", cause = e)
        }
        clock.syncClockFromResponse(url, resp.headers)
        if (resp.status != 200) throw WindowsAuthException("auth: load bag HTTP ${resp.status}", httpStatus = resp.status)
        val doc = try {
            WindowsSupport.decodePlistOrJSON(resp.body)
        } catch (e: Exception) {
            throw WindowsAuthException("auth: decode bag: ${e.message}", cause = e)
        }
        return (doc["urlBag"] as? Map<*, *>)?.entries?.associate { (k, v) -> k.toString() to v } ?: doc
    }

    /** Go `EnsureSAP`: opens and caches a ready SAP session (Android device type 66 for AMP tokens). */
    suspend fun ensureSAP(): WindowsSapSession {
        sap?.takeIf { it.isReady() }?.let { return it }
        return sapMutex.withLock {
            sap?.takeIf { it.isReady() }?.let { return@withLock it }
            val opened = openSap()
            sap = opened
            opened
        }
    }

    private suspend fun openSap(): WindowsSapSession {
        val bag = loadBag()
        val base = baseHeaders().toMutableMap()
        base.remove("X-Apple-AMD")
        base.remove("X-Apple-AMD-M")
        base.remove("X-Apple-Store-Front")
        return sapOpener.open(WindowsSapOpenRequest(WindowsSupport.plistDictOf(bag), base, "android", 66u))
    }

    /**
     * Go `StoreClient.RequestWithOptions`: BaseHeaders + X-Dsid/X-Token + session storefront + cookies,
     * optional SAP X-Apple-ActionSignature (regenerated per attempt), GET-only retry on transient EOF,
     * clock sync and cookie capture.
     */
    suspend fun requestWithOptions(
        session: WindowsStoreSession,
        method: String,
        rawURL: String,
        extraHeaders: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
        opts: WindowsRequestOptions = WindowsRequestOptions(),
    ): WindowsHttpResponse {
        var url = rawURL
        if (!url.contains("://")) {
            val loaded = loadBag()
            val target = loaded[url] as? String ?: ""
            if (target.isEmpty()) throw WindowsAuthException("auth: unknown bag endpoint \"$url\"")
            url = target
        }
        val hdrs = baseHeaders().toMutableMap()
        val hasExplicitCT = extraHeaders.keys.any { it.equals("content-type", true) }
        if (method.equals("GET", true) && !hasExplicitCT) {
            hdrs.keys.removeAll { it.equals("Content-Type", true) }
        }
        for ((k, v) in extraHeaders) {
            when (k.lowercase()) {
                "x-token", "x-dsid", "cookie", "x-apple-actionsignature", "x-apple-amd", "x-apple-amd-m" -> continue
            }
            hdrs.keys.removeAll { it.equals(k, true) }
            hdrs[k] = v
        }
        hdrs["X-Dsid"] = session.dsid
        hdrs["X-Token"] = session.passwordToken
        if (session.storefront.isNotEmpty()) hdrs["X-Apple-Store-Front"] = session.storefront
        if (session.cookies != null) {
            val cookieHeader = session.cookies.header(url)
            if (cookieHeader.isNotEmpty()) hdrs["Cookie"] = cookieHeader
        }
        val maxAttempts = if (method.equals("GET", true) && (body == null || body.isEmpty())) 2 else 1
        val signInput = opts.signData ?: body ?: ByteArray(0)
        var lastError: Throwable? = null
        var attempt = 0
        while (attempt < maxAttempts) {
            val activeSap = sap
            if (!opts.noSign && activeSap != null && activeSap.isReady()) {
                hdrs["X-Apple-ActionSignature"] = activeSap.base64Sign(signInput)
            }
            try {
                val resp = WindowsSupport.doHttpOnce(http, method, url, hdrs, body, followRedirects = true)
                clock.syncClockFromResponse(url, resp.headers)
                session.cookies?.let { WindowsSupport.addCookiesFromHeaders(it, url, resp.headers) }
                return resp
            } catch (e: Throwable) {
                if (e is CancellationException) throw e
                lastError = e
                val retry = attempt + 1 < maxAttempts && WindowsSupport.isTransientTransportEof(e) && currentCoroutineContext().isActive
                if (!retry) break
                if (http is IdleConnectionCloser) {
                    try { http.closeIdleConnections() } catch (_: Exception) { /* best effort */ }
                }
                if (!currentCoroutineContext().isActive) break
                attempt++
            }
        }
        throw lastError ?: IllegalStateException("request failed")
    }

    /** Go `StoreClient.ExchangeAPIToken`: signed-actions GET for the developer API JWT. */
    suspend fun exchangeApiToken(
        session: WindowsStoreSession?,
        clientId: String = DEFAULT_CLIENT_ID,
        version: Int = 1,
    ): String {
        if (session == null) throw WindowsAuthException("auth: nil store session")
        val effectiveClientId = clientId.ifEmpty { DEFAULT_CLIENT_ID }
        val effectiveVersion = if (version <= 0) 1 else version
        val loadedBag = try {
            loadBag()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        var baseUrl = SF_API_TOKEN_BASE_URL
        if (loadedBag != null) {
            val u = loadedBag["sf-api-token-service-url"] as? String
            if (u != null && (u.startsWith("https://", true) || u.startsWith("http://", true))) baseUrl = u
        }
        val targetUrl = "$baseUrl?clientId=${WindowsSupport.queryEscape(effectiveClientId)}&version=$effectiveVersion"

        val signHeaders = LinkedHashMap<String, String>()
        val sf = WindowsSupport.firstNonEmpty(session.storefront, storefront)
        if (sf.isNotEmpty()) signHeaders["X-Apple-Store-Front"] = sf
        val mid = profile.machineIdHeader()
        if (mid.isNotEmpty()) signHeaders["X-Apple-AMD-M"] = mid
        if (session.dsid.isNotEmpty()) signHeaders["X-Dsid"] = session.dsid
        val signData = buildSignedActionsPayload(loadedBag?.let { WindowsSupport.plistDictOf(it) }, targetUrl, signHeaders, "apiToken")

        val resp = try {
            requestWithOptions(
                session, "GET", targetUrl, mapOf("Accept" to "*/*"), null,
                WindowsRequestOptions(signData = signData),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            throw WindowsAuthException("auth: apiToken request: ${e.message}", cause = e)
        }
        if (resp.status != 200) {
            val errDoc = tryDecodeReply(resp.body)
            logAmpHttpFailure(
                step = "apiToken",
                resp = resp,
                doc = errDoc,
                extras = mapOf(
                    "protocol" to protocol,
                    "bag_loaded" to (loadedBag != null),
                    "bag_has_sa" to ((((loadedBag?.get("signed-actions") as? Map<*, *>)?.get("apiToken")) != null)),
                    "sf_present" to sf.isNotEmpty(),
                    "cookie_present" to (session.cookies?.header(targetUrl)?.isNotEmpty() == true),
                    "sign_len" to signData.size,
                ),
            )
            val failure = classifySessionFailure(resp.status, errDoc)
            if (failure != null) {
                throw WindowsAuthException(
                    "${ErrSessionExpired().message}: apiToken ${failure.reason}",
                    sessionExpired = true, httpStatus = resp.status,
                    failureType = failure.failureType, errorCode = failure.errorCode,
                )
            }
            throw WindowsAuthException("auth: apiToken HTTP ${resp.status}", httpStatus = resp.status)
        }
        val doc = try {
            WindowsSupport.parseJsonMap(resp.body)
        } catch (e: Exception) {
            throw WindowsAuthException("auth: decode apiToken reply: ${e.message}", cause = e)
        }
        val token = doc?.get("token") as? String ?: ""
        if (token.isEmpty()) throw WindowsAuthException("auth: apiToken returned no token")
        return token
    }

    /** Go `StoreClient.ExchangeMediaUserToken`: unsigned createMusicToken POST. */
    suspend fun exchangeMediaUserToken(
        session: WindowsStoreSession?,
        assertion: String,
        nowMs: Long? = null,
        bundleID: String = "",
        bundleVersion: String = "",
    ): String {
        if (session == null) throw WindowsAuthException("auth: nil store session")
        if (assertion.trim().isEmpty()) throw WindowsAuthException("auth: empty assertion token")
        val now = nowMs?.takeIf { it != 0L } ?: nowMillis()
        val effectiveBundleId = bundleID.ifEmpty { DEFAULT_BUNDLE_ID }
        val effectiveBundleVersion = bundleVersion.ifEmpty { DEFAULT_AGENT }
        val loadedBag = try {
            loadBag()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        var targetUrl = CREATE_MUSIC_TOKEN_URL
        if (loadedBag != null) {
            val u = loadedBag["createMusicToken"] as? String
            if (u != null && (u.startsWith("https://", true) || u.startsWith("http://", true))) targetUrl = u
        }
        val profGuid = profile.metadata.guid
        val guid = if (protocol.equals("store", ignoreCase = true)) {
            WindowsSupport.firstNonEmpty(profile.metadata.storeGuid, profGuid, session.guid)
        } else {
            WindowsSupport.firstNonEmpty(session.guid, profGuid)
        }
        val body = buildJsonObject {
            put("assertion", assertion)
            put("guid", guid)
            put("tcc-acceptance-date", now.toString())
        }.toString().encodeToByteArray()
        val headers = mapOf(
            "Content-Type" to "application/json; charset=UTF-8",
            "X-Apple-Requesting-Bundle-Id" to effectiveBundleId,
            "X-Apple-Requesting-Bundle-Version" to effectiveBundleVersion,
            "Accept" to "application/json",
        )
        val resp = try {
            requestWithOptions(session, "POST", targetUrl, headers, body, WindowsRequestOptions(noSign = true))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            throw WindowsAuthException("auth: createMusicToken request: ${e.message}", cause = e)
        }
        if (resp.status != 200) {
            val errDoc = tryDecodeReply(resp.body)
            val guidKind = when {
                guid.isEmpty() -> "empty"
                guid.contains('.') -> "windows"
                guid.length == 12 && guid.all { it in '0'..'9' || it in 'A'..'F' || it in 'a'..'f' } -> "store"
                else -> "other"
            }
            logAmpHttpFailure(
                step = "createMusicToken",
                resp = resp,
                doc = errDoc,
                extras = mapOf(
                    "protocol" to protocol,
                    "bag_loaded" to (loadedBag != null),
                    "guid_kind" to guidKind,
                    "cookie_present" to (session.cookies?.header(targetUrl)?.isNotEmpty() == true),
                    "bundle_match" to (effectiveBundleVersion == userAgent),
                ),
            )
            val failure = classifySessionFailure(resp.status, errDoc)
            if (failure != null) {
                throw WindowsAuthException(
                    "${ErrSessionExpired().message}: createMusicToken ${failure.reason}",
                    sessionExpired = true, httpStatus = resp.status,
                    failureType = failure.failureType, errorCode = failure.errorCode,
                )
            }
            throw WindowsAuthException("auth: createMusicToken HTTP ${resp.status}", httpStatus = resp.status)
        }
        val doc = try {
            WindowsSupport.decodePlistOrJSON(resp.body)
        } catch (e: Exception) {
            throw WindowsAuthException("auth: decode createMusicToken reply: ${e.message}", cause = e)
        }
        return extractWindowsMediaToken(resp.status, doc)
    }

    private suspend fun resolveAmpRuntime(): WindowsStoreRuntime {
        if (!protocol.equals("windows", ignoreCase = true)) return this
        ampRuntime?.let { return it }
        return ampMutex.withLock {
            ampRuntime?.let { return@withLock it }
            // AMP tokens use the Android Store bag (including x-apple-amd-m and x-dsid in
            // signed-actions.apiToken), Android UA, and a deviceType=66 SAP session rather than
            // the Windows login client's legacy SAP/bag/UA.
            val created = WindowsStoreRuntime(
                http = http,
                profile = profile,
                options = WindowsStoreClientOptions(
                    userAgent = profile.userAgent(),
                    bagUrl = STORE_BAG_URL,
                    nowMsFn = nowMsFn,
                    protocol = "store",
                    sapOpener = sapOpener,
                ),
            )
            ampRuntime = created
            created
        }
    }

    /**
     * Android Store direct login (`amcore-hiro-go` `StoreClient.Login`):
     * loads `STORE_BAG_URL`, opens Android SAP (deviceType=66), and posts signed XML plist
     * credentials to `authenticateAccount` with optional 2FA retry (`attempt=2`).
     */
    suspend fun login(
        email: String,
        password: String,
        twoFactorCode: String = "",
        twoFactorFn: (suspend () -> String)? = null,
        guid: String = "",
    ): WindowsStoreSession {
        if (email.isEmpty() || password.isEmpty()) {
            throw WindowsAuthException("auth: email and password are required")
        }
        val loadedBag = loadBag()
        var authURL = (loadedBag["authenticateAccount"] as? String).orEmpty()
        if (!authURL.startsWith("https://", ignoreCase = true) && !authURL.startsWith("http://", ignoreCase = true)) {
            throw WindowsAuthException("auth: bag missing authenticateAccount URL")
        }
        val activeSap = ensureSAP()
        val effectiveGuid = WindowsSupport.firstNonEmpty(
            guid.trim(),
            profile.metadata.storeGuid,
            profile.metadata.guid,
            profile.storeId(),
        )
        if (effectiveGuid.isEmpty()) {
            throw WindowsAuthException("auth: login requires a device GUID")
        }
        val jar = CookieJar()
        var code = if (twoFactorCode.trim().isNotEmpty()) WindowsSupport.cleanSixDigitCode(twoFactorCode) else ""
        var retried = false
        var storefrontSwitched = false
        var redirects = 0
        while (true) {
            val attempt = if (code.isNotEmpty() || retried) "2" else "1"
            val payload = linkedMapOf<String, Any?>(
                "attempt" to attempt,
                "appleId" to email,
                "password" to (password + code),
                "rmp" to "0",
                "createSession" to "true",
                "why" to "signIn",
                "guid" to effectiveGuid,
            )
            val body = WindowsSupport.encodePlistXml(payload)
            val headers = baseHeaders().toMutableMap()
            val cookieHeader = jar.header(authURL)
            if (cookieHeader.isNotEmpty()) headers["Cookie"] = cookieHeader
            headers["X-Apple-ActionSignature"] = activeSap.base64Sign(body)

            val resp = try {
                WindowsSupport.doHttpOnce(http, "POST", authURL, headers, body, followRedirects = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                throw WindowsAuthException("auth: store login request: ${WindowsSupport.transportMessage(e)}", cause = e)
            }
            clock.syncClockFromResponse(authURL, resp.headers)
            WindowsSupport.addCookiesFromHeaders(jar, authURL, resp.headers)

            if (resp.status == 302 || resp.status == 307) {
                val rawLocation = (resp.header("Location") ?: "").trim()
                redirects++
                if (rawLocation.isEmpty() || redirects > 3) {
                    throw WindowsAuthException("auth: invalid store authentication redirect")
                }
                authURL = if (rawLocation.startsWith("/")) storeOrigin(authURL) + rawLocation else rawLocation
                continue
            }
            if (resp.status != 200) {
                throw WindowsAuthException("auth: store authentication HTTP ${resp.status}", httpStatus = resp.status)
            }
            val res = try {
                WindowsSupport.decodePlistOrJSON(resp.body)
            } catch (e: Exception) {
                throw WindowsAuthException("auth: decode store login reply: ${e.message}", cause = e)
            }
            val action = (res["action"] as? Map<*, *>)?.entries?.associate { (k, v) -> k.toString() to v }
            val actionKind = WindowsSupport.stringField(action, "kind")
            val mAllowed = res["m-allowed"] as? Boolean ?: false
            val dsid = WindowsSupport.stringField(res, "dsPersonId")
            val pwTok = WindowsSupport.stringField(res, "passwordToken")
            val accepted = mAllowed && (actionKind == "SetUserAndReset" || action.isNullOrEmpty())
            if (accepted && dsid.isNotEmpty() && pwTok.isNotEmpty()) {
                WindowsSupport.mergeBodyCookies(jar, authURL, res["cookies"])
                val sf = WindowsSupport.firstNonEmpty(
                    resp.header("X-Set-Apple-Store-Front") ?: "",
                    resp.header("X-Apple-Store-Front") ?: "",
                    storefront,
                )
                if (sf.isNotEmpty()) storefront = sf
                return WindowsStoreSession(
                    guid = effectiveGuid,
                    userAgent = userAgent,
                    machineId = profile.machineIdHeader(),
                    storefront = sf,
                    dsid = dsid,
                    passwordToken = pwTok,
                    cookies = jar,
                    account = res,
                )
            }
            val errCode = WindowsSupport.cleanCode(res["errorCode"])
            val failure = WindowsSupport.cleanCode(res["failureType"])
            val custMsg = WindowsSupport.stringField(res, "customerMessage")
            val nextSF = (resp.header("X-Set-Apple-Store-Front") ?: "").trim()
            if (!storefrontSwitched && actionKind == "SetUserAndReset" && failure.isEmpty() && errCode.isEmpty() && nextSF.isNotEmpty()) {
                if (nextSF != storefront) {
                    storefront = nextSF
                    storefrontSwitched = true
                    code = ""
                    continue
                }
            }
            if (errCode == "-22947" || (failure.isEmpty() && custMsg == "MZFinance.BadLogin.Configurator_message")) {
                if (code.isNotEmpty()) {
                    throw WindowsAuthException(
                        "auth: verification code rejected",
                        httpStatus = resp.status,
                        failureType = failure,
                        errorCode = errCode.ifEmpty { "-22947" },
                    )
                }
                if (twoFactorFn == null) {
                    throw WindowsAuthException(
                        "auth: two-factor authentication (2FA) code required",
                        httpStatus = resp.status,
                        failureType = failure,
                        errorCode = errCode.ifEmpty { "-22947" },
                    )
                }
                code = WindowsSupport.cleanSixDigitCode(twoFactorFn())
                continue
            }
            if (failure == "-5000" && !retried && code.isEmpty()) {
                retried = true
                continue
            }
            throw WindowsAuthException(
                formatStoreRejection(res, "auth: store authentication rejected"),
                httpStatus = resp.status,
                failureType = failure,
                errorCode = errCode,
            )
        }
    }

    /** Go `StoreClient.AcquireAMPTokens`: EnsureSAP -> signed apiToken GET -> unsigned createMusicToken POST. */
    suspend fun acquireAmpTokens(session: WindowsStoreSession): AMPTokens {
        val target = resolveAmpRuntime()
        if (target !== this) return target.acquireAmpTokens(session)
        ampSignInLog.fine("amp_step=start protocol=$protocol")
        try {
            ensureSAP()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            ampSignInLog.fine("amp_step=open_sap_failed type=${e::class.simpleName}")
            throw WindowsAuthException("auth: open SAP for AMP tokens: ${e.message}", cause = e)
        }
        ampSignInLog.fine("amp_step=sap_ok")
        val startedMs = localNowMs()
        val apiTok = exchangeApiToken(session, DEFAULT_CLIENT_ID, 1)
        ampSignInLog.fine("amp_step=api_token_ok")
        val mut = exchangeMediaUserToken(session, apiTok, serverNowMs(), DEFAULT_BUNDLE_ID, userAgent.ifEmpty { DEFAULT_AGENT })
        ampSignInLog.fine("amp_step=media_token_ok")
        val exp = parseJwtExp(apiTok) ?: 0.0
        return AMPTokens(
            apiToken = apiTok,
            mediaUserToken = mut,
            apiTokenExpiresAt = exp,
            acquiredAt = startedMs / 1000.0,
        )
    }

    companion object {
        const val DEFAULT_CLIENT_ID: String = "musicAndroid"
        const val DEFAULT_BUNDLE_ID: String = "com.apple.android.music"
        const val DEFAULT_AGENT: String = "Music/6.0 Android/14 model/Pixel 8 build/1447 (dt:66)"
        const val SF_API_TOKEN_BASE_URL: String = "https://sf-api-token-service.itunes.apple.com/apiToken"
        const val CREATE_MUSIC_TOKEN_URL: String = "https://play.itunes.apple.com/WebObjects/MZPlay.woa/wa/createMusicToken"

        /**
         * Store runtime factory. When [WindowsStoreClientOptions.sapOpener] is absent it binds the
         * concrete `openSAPSession` adapter to the same transport used for Store requests; explicit
         * openers/fakes in [options] are preserved.
         */
        fun create(
            http: AmHttpClient? = null,
            profile: WindowsAdiProfile,
            options: WindowsStoreClientOptions = WindowsStoreClientOptions(),
        ): WindowsStoreRuntime = WindowsStoreRuntime(http, profile, options)
    }
}

/** Returns true when a persisted session User-Agent belongs to the legacy Windows `(dt:2)` flow. */
fun isLegacyWindowsUserAgent(userAgent: String): Boolean =
    userAgent.contains("(dt:2)", ignoreCase = true) ||
        userAgent.contains("AMPLibraryAgent", ignoreCase = true)

private val storeOriginRegex = Regex("^https?://[^/]+", RegexOption.IGNORE_CASE)
private fun storeOrigin(url: String): String = storeOriginRegex.find(url)?.value ?: ""

/**
 * Android Store direct login (`amcore-hiro-go` `StoreClient.Login`):
 * loads `STORE_BAG_URL`, opens Android SAP (deviceType=66), authenticates directly against
 * `authenticateAccount` with the provisioned Store ADI profile and `(dt:66)` User-Agent,
 * returning an Android-bound session compatible with `acquireAmpTokens` and `StoreFairPlayClient`.
 */
suspend fun establishStoreSession(
    http: AmHttpClient?,
    options: EstablishWindowsSessionOptions,
): WindowsSessionBundle {
    val storeProfile = options.storeProfile
        ?: throw WindowsAuthException("auth: establishStoreSession requires a store device profile")
    val clientHttp = http ?: createDefaultAmHttpClient()
    val ua = options.userAgent.trim().ifEmpty { storeProfile.userAgent() }
    val bagUrl = options.bagUrl.trim().ifEmpty { STORE_BAG_URL }
    val runtime = WindowsStoreRuntime(
        http = clientHttp,
        profile = storeProfile,
        options = WindowsStoreClientOptions(
            userAgent = ua,
            bagUrl = bagUrl,
            nowMsFn = options.nowMsFn,
            protocol = "store",
        ),
    )
    val session = runtime.login(
        email = options.email,
        password = options.password,
        twoFactorFn = options.twoFactorFn,
        guid = options.guid,
    )
    val gsa = WindowsGSALoginResult(
        session = session.account,
        adsid = options.email.trim(),
        dsid = session.dsid,
        pet = "",
    )
    return WindowsSessionBundle(
        windowsProfile = storeProfile,
        storeProfile = storeProfile,
        storeClient = runtime,
        storeSession = session,
        gsa = gsa,
    )
}

/** Go `storefrontFromBag`: numeric storefront plus header suffix. */
fun storefrontFromBag(bag: Map<String, Any?>): String {
    val id = WindowsSupport.stringField(bag, "storeFrontId")
    if (id.isEmpty()) return ""
    return id + WindowsSupport.stringField(bag, "storefront-header-suffix")
}

/** Go `extractMediaToken(status, doc)` for createMusicToken replies (JSON or plist maps). */
fun extractWindowsMediaToken(status: Int, doc: Map<String, Any?>): String {
    val direct = doc["token"] as? String
    if (direct != null && direct.isNotEmpty()) return direct
    for ((k, v) in doc) {
        if (k.endsWith("_token")) {
            val tok = v as? String
            if (tok != null && tok.isNotEmpty()) return tok
        }
    }
    val failure = classifySessionFailure(status, doc)
    if (failure != null) {
        throw WindowsAuthException(
            "${ErrSessionExpired().message}: createMusicToken ${failure.reason}",
            sessionExpired = true, httpStatus = status,
            failureType = failure.failureType, errorCode = failure.errorCode,
        )
    }
    val customerMessage = WindowsSupport.stringField(doc, "customerMessage")
    val failureType = WindowsSupport.stringField(doc, "failureType")
    if (customerMessage.isNotEmpty() || failureType.isNotEmpty()) {
        throw WindowsAuthException(
            "auth: createMusicToken refused (failure=${failureType.ifEmpty { "-" }}, message=${customerMessage.ifEmpty { "-" }})",
            failureType = failureType, errorCode = WindowsSupport.cleanCode(doc["errorCode"]),
        )
    }
    throw WindowsAuthException("auth: createMusicToken returned no token")
}

private val ampSignInLog: AmLogger = amLogger("dev.mochiplay.applemusic.signin")
private val safeDiagTokenRegex = Regex("^[A-Za-z0-9_.-]{1,40}$")
private val safeContentTypeRegex = Regex("^[A-Za-z0-9_.+-]{1,24}/[A-Za-z0-9_.+-]{1,32}$")

private fun safeDiagToken(raw: Any?): String {
    val text = when (raw) {
        null -> ""
        is String -> raw.trim()
        is Number, is Boolean -> raw.toString()
        else -> ""
    }
    return text.takeIf { it.isNotEmpty() && safeDiagTokenRegex.matches(it) } ?: "none"
}

private fun tryDecodeReply(body: ByteArray): Map<String, Any?>? {
    if (body.isEmpty()) return null
    return try {
        WindowsSupport.decodePlistOrJSON(body)
    } catch (_: Exception) {
        null
    }
}

private fun bodyKindOf(body: ByteArray): String {
    val trimmed = body.dropWhile { it == ' '.code.toByte() || it == '\t'.code.toByte() || it == '\r'.code.toByte() || it == '\n'.code.toByte() }
    if (trimmed.isEmpty()) return "empty"
    return when (trimmed[0]) {
        '{'.code.toByte() -> "json"
        '<'.code.toByte() -> "xml"
        else -> "other"
    }
}

private fun logAmpHttpFailure(
    step: String,
    resp: WindowsHttpResponse,
    doc: Map<String, Any?>?,
    extras: Map<String, Any>,
) {
    // Only fixed names, counts, booleans and tightly filtered short code tokens.
    val amdAction = safeDiagToken(resp.header("x-apple-amd-action"))
    val contentType = resp.header("content-type")?.substringBefore(';')?.trim()?.lowercase()
        ?.takeIf { safeContentTypeRegex.matches(it) } ?: "none"
    val statusCode = safeDiagToken(doc?.get("status"))
    val failureType = safeDiagToken(doc?.get("failureType"))
    val errorCode = safeDiagToken(doc?.get("errorCode") ?: doc?.get("code"))
    val extraText = extras.entries.joinToString(" ") { (k, v) -> "$k=$v" }
    val msg = "amp_step=${step}_failed http=${resp.status} amd_action=$amdAction body_kind=${bodyKindOf(resp.body)} body_len=${resp.body.size} ct=$contentType status=$statusCode failure_type=$failureType error_code=$errorCode" +
        if (extraText.isNotEmpty()) " $extraText" else ""
    ampSignInLog.fine(msg)
}

