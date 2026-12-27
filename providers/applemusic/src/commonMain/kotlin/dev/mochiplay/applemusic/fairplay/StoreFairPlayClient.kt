package dev.mochiplay.applemusic.fairplay

import kotlin.concurrent.Volatile

import dev.mochiplay.applemusic.account.ErrDeviceLimitReached
import dev.mochiplay.applemusic.account.ErrSessionExpired
import dev.mochiplay.applemusic.account.WindowsHttpResponse
import dev.mochiplay.applemusic.account.WindowsStoreRuntime
import dev.mochiplay.applemusic.account.WindowsStoreSession
import dev.mochiplay.applemusic.account.classifySessionFailure
import dev.mochiplay.applemusic.account.decodeWindowsPlaybackResponse
import dev.mochiplay.applemusic.account.isDeviceLimitDoc
import dev.mochiplay.applemusic.classic.ClassicAsset
import dev.mochiplay.applemusic.classic.ClassicSeedContext
import dev.mochiplay.applemusic.classic.ExtractClassicAssets
import dev.mochiplay.applemusic.internal.http.AmRequest
import dev.mochiplay.applemusic.internal.http.RequestOptions
import dev.mochiplay.applemusic.internal.platform.AmFile
import dev.mochiplay.applemusic.internal.platform.AmFileOutputStream
import dev.mochiplay.applemusic.internal.platform.use
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put

const val FAIRPLAY_CERT_URL: String = "https://s.mzstatic.com/skdtool_2021_certbundle.bin"
const val FAIRPLAY_FPS_URL: String = "https://play.itunes.apple.com/WebObjects/MZPlay.woa/music/fps"
const val FAIRPLAY_DISPATCH_URL: String = "https://play.itunes.apple.com/WebObjects/MZPlay.woa/wa/subPlaybackDispatch"
const val FAIRPLAY_CERT_USER_AGENT: String = "Music/6.0 Android/14 model/Pixel 8 build/1447 (dt:66)"
const val FAIRPLAY_LEASE_RENEW_BUFFER_MS: Long = 60_000L

/** Rich parsed subPlaybackDispatch result backed by a signed Store session. */
data class StoreDispatchResult(
    val masterUrl: String,
    val inlineCkc: ByteArray?,
    val title: String,
    val raw: Map<String, Any?>,
    val sbsyncPacket: ByteArray,
    val classicAssets: List<ClassicAsset>,
    val subKeyBag: ByteArray?,
) {
    val MasterURL: String get() = masterUrl
    val InlineCKC: ByteArray? get() = inlineCkc
    val SBSyncPacket: ByteArray get() = sbsyncPacket
    // Go-style method spellings for fields whose PascalCase property would clash on the JVM.
    fun Title(): String = title
    fun Raw(): Map<String, Any?> = raw
    fun ClassicAssets(): List<ClassicAsset> = classicAssets
    fun SubKeyBag(): ByteArray? = subKeyBag
}

/** Validated lease response from the JSON subPlaybackDispatch action. */
data class StoreLeaseResult(
    val durationSeconds: Long,
    val offlineSlotAvailable: Boolean?,
    val subKeyBag: ByteArray?,
    val raw: Map<String, Any?>,
    val sbsyncPacket: ByteArray,
) {
    val SBSyncPacket: ByteArray get() = sbsyncPacket
    fun DurationSeconds(): Long = durationSeconds
    fun OfflineSlotAvailable(): Boolean? = offlineSlotAvailable
    fun SubKeyBag(): ByteArray? = subKeyBag
    fun Raw(): Map<String, Any?> = raw
}

/**
 * Concrete Store/network-backed FairPlay client built on the ported Windows Store runtime
 * ([WindowsStoreRuntime]) and authenticated session ([WindowsStoreSession]).
 *
 * It is the primary [FairPlayLicenseTransport] for [PortedFairPlayEngine] and also implements
 * the certificate fetch, subPlaybackDispatch, lease renewal and Classic asset extraction paths
 * from the reference Go `amcore.Client`.
 */
class StoreFairPlayClient(
    val runtime: WindowsStoreRuntime,
    val session: WindowsStoreSession,
    val certPath: String = "",
    val stateDir: String = "",
    val certUrl: String = FAIRPLAY_CERT_URL,
    val fpsUrl: String = FAIRPLAY_FPS_URL,
    val dispatchUrl: String = FAIRPLAY_DISPATCH_URL,
    val certUserAgent: String = FAIRPLAY_CERT_USER_AGENT,
    seedContext: ClassicSeedContext? = null,
    val leaseStore: FairPlayLeaseStore? = null,
    private val nowMsFn: (() -> Long)? = null,
    private val sbsyncGenerator: ((dsid: Long, syncType: Int, profileData: ByteArray, machineId18: ByteArray, opts: SBSyncOptions) -> ByteArray)? = null,
) : FairPlayLicenseTransport {

    /** Account-bound Classic seed context (public so a Store-backed Classic port can share it). */
    val classicSeedContext: ClassicSeedContext = seedContext ?: ClassicSeedContext()

    private val certMutex = Mutex()
    private var memoryCert: ByteArray? = null
    @Volatile
    private var certGeneration: Long = 0L

    /** Go `Client.EffectiveGUID`: store profile GUID, session GUID, or derived Store ID. */
    fun effectiveGUID(): String {
        val profileGuid = runtime.profile.metadata.guid
        if (profileGuid.isNotBlank()) return profileGuid
        if (session.guid.isNotBlank()) return session.guid
        return try {
            runtime.profile.storeId()
        } catch (_: Exception) {
            ""
        }
    }

    /**
     * Derives the engine [DeviceIdentity] from the runtime profile metadata (GUID, Android ID,
     * device ID) and derived helper resources. Never invents credentials beyond the profile.
     */
    fun deviceIdentity(): DeviceIdentity? {
        val meta = runtime.profile.metadata
        val guid = effectiveGUID()
        val androidId = meta.androidId
        if (guid.isBlank() && androidId.isBlank()) return null
        var derived: DeviceIdentity? = null
        if (androidId.length == 16 && androidId.all { it in '0'..'9' || it in 'a'..'f' }) {
            derived = try {
                BuildIdentity(androidId, GUIDF2(guid) ?: "", "store")
            } catch (_: Exception) {
                null
            }
        }
        if (derived != null) {
            return derived.copy(
                AndroidID = androidId,
                GUID = guid.ifEmpty { derived.GUID },
                DeviceID = meta.deviceId.ifEmpty { derived.DeviceID },
                Origin = "store",
            )
        }
        return DeviceIdentity(
            AndroidID = androidId,
            GUID = guid,
            DeviceID = meta.deviceId.ifEmpty {
                if (androidId.isNotEmpty()) {
                    try { DeviceIDFromAndroidID(androidId) } catch (_: Exception) { "" }
                } else {
                    ""
                }
            },
            Origin = "store",
        )
    }

    /** Go `Client.CDNHeaders`: public media headers never carry Store cookies. */
    fun cdnHeaders(): Map<String, String> {
        val ua = session.userAgent.trim().ifEmpty { FAIRPLAY_CERT_USER_AGENT }
        return mapOf("User-Agent" to ua)
    }

    private fun nowMs(): Long = nowMsFn?.invoke() ?: runtime.serverNowMs()

    private fun dsidULong(): ULong {
        val raw = session.dsid.trim()
        if (raw.isEmpty() || raw.any { it !in '0'..'9' }) {
            throw FairPlayException(FairPlayErrorCode.INVALID_REQUEST, "amcore: invalid session dsid \"${session.dsid}\": invalid syntax")
        }
        return raw.toULongOrNull() ?: throw FairPlayException(
            FairPlayErrorCode.INVALID_REQUEST,
            "amcore: invalid session dsid \"${session.dsid}\": value out of range",
        )
    }

    private fun machineIdForGUID(guid: String): ByteArray = try {
        MachineID18FromGUID(guid)
    } catch (e: Exception) {
        throw FairPlayException(FairPlayErrorCode.INVALID_REQUEST, e.message ?: "sbsync: invalid guid", cause = e)
    }

    private fun generateSbsync(dsid: Long, syncType: Int, profileData: ByteArray, mid18: ByteArray, opts: SBSyncOptions): ByteArray {
        try {
            sbsyncGenerator?.let { return it(dsid, syncType, profileData, mid18, opts) }
            return GenerateSBSync(dsid, syncType, profileData, mid18, opts)
        } catch (e: FairPlayException) {
            throw e
        } catch (e: Exception) {
            throw FairPlayException(FairPlayErrorCode.INVALID_REQUEST, "amcore: generate sbsync: ${e.message ?: e::class.simpleName}", cause = e)
        }
    }

    // ---- certificate fetch / cache -------------------------------------------------------

    /**
     * Returns the DER certificate bundle. Priority: in-memory cache, explicit [certPath],
     * [stateDir]/fps_cert.der cache, then network fetch. Concurrent cold fetches are serialized
     * through a [Mutex] and re-check the cache, so only one HTTP request is issued.
     */
    suspend fun fetchCertificate(forceRefresh: Boolean = false): ByteArray {
        val startGeneration = certGeneration
        return certMutex.withLock {
            if (!forceRefresh) {
                memoryCert?.let { return@withLock it.copyOf() }
                if (certPath.isNotEmpty()) {
                    val raw = readExplicitCertificate()
                    memoryCert = raw.copyOf()
                    certGeneration++
                    return@withLock raw.copyOf()
                }
                val disk = readDiskCache()
                if (disk != null) {
                    memoryCert = disk.copyOf()
                    certGeneration++
                    return@withLock disk.copyOf()
                }
            } else {
                if (certPath.isNotEmpty()) {
                    val raw = readExplicitCertificate()
                    memoryCert = raw.copyOf()
                    certGeneration++
                    return@withLock raw.copyOf()
                }
                if (certGeneration != startGeneration) {
                    memoryCert?.let { return@withLock it.copyOf() }
                }
            }
            val raw = fetchCertificateFromNetwork()
            memoryCert = raw.copyOf()
            certGeneration++
            if (stateDir.isNotEmpty()) {
                try {
                    writeAtomic(AmFile(stateDir, "fps_cert.der"), raw)
                } catch (_: Exception) {
                    // The Go reference ignores cache-write failures after a successful fetch.
                }
            }
            raw.copyOf()
        }
    }

    /** Convenience wrapper matching the engine's [FairPlayCertificate] carrier. */
    suspend fun fetchFairPlayCertificate(forceRefresh: Boolean = false): FairPlayCertificate =
        FairPlayCertificate(data = fetchCertificate(forceRefresh), version = 1)

    suspend fun certificate(forceRefresh: Boolean = false): FairPlayCertificate = fetchFairPlayCertificate(forceRefresh)

    /** Alias for the DER certificate bundle fetch. */
    suspend fun fpsCertificate(forceRefresh: Boolean = false): ByteArray = fetchCertificate(forceRefresh)

    private fun validateCertificate(raw: ByteArray): Boolean = try {
        SelectLeafCert(raw)
        true
    } catch (_: Exception) {
        false
    }

    private fun readExplicitCertificate(): ByteArray {
        val raw = try {
            AmFile(certPath).readBytes()
        } catch (e: Exception) {
            throw FairPlayException(
                FairPlayErrorCode.CERTIFICATE_UNAVAILABLE,
                "amcore: read cert $certPath: ${e.message ?: e::class.simpleName}",
                cause = e,
            )
        }
        try {
            SelectLeafCert(raw)
        } catch (e: Exception) {
            throw FairPlayException(
                FairPlayErrorCode.CERTIFICATE_UNAVAILABLE,
                "amcore: validate cert $certPath: ${e.message ?: e::class.simpleName}",
                cause = e,
            )
        }
        return raw
    }

    private fun readDiskCache(): ByteArray? {
        if (stateDir.isEmpty()) return null
        val cache = AmFile(stateDir, "fps_cert.der")
        if (!cache.isFile() || cache.length() <= 0L) return null
        val raw = try {
            cache.readBytes()
        } catch (_: Exception) {
            return null
        }
        if (raw.isEmpty() || !validateCertificate(raw)) return null
        return raw
    }

    private suspend fun fetchCertificateFromNetwork(): ByteArray {
        val req = AmRequest(
            method = "GET",
            url = certUrl,
            headers = mapOf("User-Agent" to certUserAgent),
            body = null,
            options = RequestOptions(
                followRedirects = true,
                timeoutMs = 30_000L,
                connectTimeoutMs = 15_000L,
                sign = false,
                includeCookies = false,
                redactLogs = true,
            ),
        )
        val response = try {
            runtime.http.execute(req)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw FairPlayException(
                FairPlayErrorCode.NETWORK_ERROR,
                "amcore: fetch FPS cert: ${e.message ?: e::class.simpleName}",
                cause = e,
            )
        }
        val body = try {
            response.readAllBytes()
        } catch (e: Exception) {
            throw FairPlayException(FairPlayErrorCode.NETWORK_ERROR, "amcore: fetch FPS cert: ${e.message}", cause = e)
        } finally {
            try { response.close() } catch (_: Exception) { /* best effort */ }
        }
        if (response.statusCode != 200) {
            throw FairPlayException(
                FairPlayErrorCode.NETWORK_ERROR,
                "amcore: fetch FPS cert HTTP ${response.statusCode}",
                response.statusCode,
            )
        }
        val raw = if (body.size > (1 shl 20)) body.copyOf(1 shl 20) else body
        try {
            SelectLeafCert(raw)
        } catch (e: Exception) {
            throw FairPlayException(
                FairPlayErrorCode.CERTIFICATE_UNAVAILABLE,
                "amcore: fetched FPS cert invalid: ${e.message ?: e::class.simpleName}",
                cause = e,
            )
        }
        return raw
    }

    private fun writeAtomic(dest: AmFile, data: ByteArray) {
        val dir = dest.absoluteFile.parentFile ?: AmFile(".")
        if (!dir.exists()) dir.mkdirs()
        val tmp = AmFile.createTempFile(".${dest.name}.", ".tmp", dir)
        try {
            AmFileOutputStream(tmp).use { out ->
                out.write(data)
                out.flush()
                try { out.sync() } catch (_: Exception) { /* best effort */ }
            }
            if (!tmp.renameTo(dest)) {
                if (dest.exists()) dest.delete()
                if (!tmp.renameTo(dest)) {
                    dest.writeBytes(data)
                }
            }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    // ---- signed Store request plumbing --------------------------------------------------

    private suspend fun storeRequest(
        method: String,
        url: String,
        headers: Map<String, String>,
        body: ByteArray?,
        op: String,
    ): WindowsHttpResponse {
        try {
            return runtime.requestWithOptions(session, method, url, headers, body)
        } catch (e: CancellationException) {
            throw e
        } catch (e: FairPlayException) {
            throw e
        } catch (e: Exception) {
            throw FairPlayException(
                FairPlayErrorCode.NETWORK_ERROR,
                "amcore: $op request: ${e.message ?: e::class.simpleName}",
                cause = e,
            )
        }
    }

    private fun retryAfterSeconds(headers: Map<String, List<String>>?): Long? {
        if (headers == null) return null
        val raw = headers.entries.firstOrNull { it.key.equals("Retry-After", true) }
            ?.value?.firstOrNull()?.trim() ?: return null
        return raw.toLongOrNull()?.takeIf { it >= 0L }
    }

    private fun httpStatusError(op: String, status: Int, headers: Map<String, List<String>>? = null): FairPlayException {
        val sf = classifySessionFailure(status, null)
        if (sf != null) {
            return FairPlayException(
                FairPlayErrorCode.SESSION_EXPIRED,
                "${ErrSessionExpired().message}: $op ${sf.reason}",
                serverStatus = status,
            )
        }
        val retryAfter = retryAfterSeconds(headers)
        val code = if (status == 429 || status == 408 || status in 500..599) {
            FairPlayErrorCode.NETWORK_ERROR
        } else {
            FairPlayErrorCode.LICENSE_DENIED
        }
        return FairPlayException(code, "amcore: $op HTTP $status", serverStatus = status, retryAfterSeconds = retryAfter)
    }

    // ---- /music/fps license transport ---------------------------------------------------

    /**
     * POSTs an SPC to `/music/fps` via the signed Store runtime and returns the validated CKC
     * response carrier. PortedFairPlayEngine validates/unwraps the CKC against retained SPC
     * materials after this transport returns.
     */
    override suspend fun acquireLicense(
        descriptor: ContentKeyDescriptor,
        challenge: SpcChallenge,
        accountId: String,
        storefront: String,
    ): CkcResponse {
        val keyUri = descriptor.keyUri.ifBlank { challenge.keyUri }.trim()
        if (keyUri.isEmpty()) {
            throw FairPlayException(FairPlayErrorCode.INVALID_REQUEST, "amcore: empty keyURI")
        }
        val adamId = descriptor.adamId.trim()
        val guid = effectiveGUID()
        val body = buildJsonObject {
            put("adamId", adamId)
            put("guid", guid)
            put("keyUri", keyUri)
            put("offline", "true")
            put("spc", base64StdEncode(challenge.payload))
        }.toString().encodeToByteArray()
        val headers = mapOf("Content-Type" to "application/json")
        val resp = storeRequest("POST", fpsUrl, headers, body, "/music/fps")
        if (resp.status != 200) throw httpStatusError("/music/fps", resp.status, resp.headers)

        val rawDoc: Map<String, Any?> = try {
            parseJsonMap(resp.body)
                ?: throw IllegalArgumentException("unexpected null JSON document")
        } catch (e: Exception) {
            throw FairPlayException(
                FairPlayErrorCode.INVALID_REQUEST,
                "amcore: decode /music/fps reply: ${e.message ?: e::class.simpleName}",
                serverStatus = resp.status,
                cause = e,
            )
        }
        val replyStatus: Int? = try {
            parseNullableIntStatus(rawDoc["status"])
        } catch (e: Exception) {
            throw FairPlayException(
                FairPlayErrorCode.INVALID_REQUEST,
                "amcore: decode /music/fps reply: invalid status field",
                serverStatus = resp.status,
                cause = e,
            )
        }
        val errorCodeText = cleanCodeValue(rawDoc["errorCode"])
        if (replyStatus != null && replyStatus != 0) {
            if (isDeviceLimitDoc(rawDoc)) {
                throw FairPlayException(
                    FairPlayErrorCode.DEVICE_LIMIT_REACHED,
                    "${ErrDeviceLimitReached().message}: /music/fps (status=$replyStatus errorCode=$errorCodeText)",
                    serverStatus = resp.status,
                )
            }
            val sf = classifySessionFailure(resp.status, rawDoc)
            if (sf != null) {
                throw FairPlayException(
                    FairPlayErrorCode.SESSION_EXPIRED,
                    "${ErrSessionExpired().message}: /music/fps ${sf.reason}",
                    serverStatus = resp.status,
                )
            }
            val msg = "amcore: /music/fps rejected SPC (status=$replyStatus errorCode=$errorCodeText)"
            throw FairPlayException(storeRejectionCode(rawDoc, errorCodeText), msg, serverStatus = resp.status)
        }
        val ckcText = rawDoc["ckc"] as? String ?: ""
        if (ckcText.isEmpty()) {
            throw FairPlayException(
                FairPlayErrorCode.INVALID_REQUEST,
                "amcore: /music/fps reply missing ckc",
                serverStatus = resp.status,
            )
        }
        val ckc = try {
            base64StdDecode(ckcText)
        } catch (e: Exception) {
            throw FairPlayException(
                FairPlayErrorCode.INVALID_REQUEST,
                "amcore: decode CKC base64: ${e.message ?: e::class.simpleName}",
                serverStatus = resp.status,
                cause = e,
            )
        }
        return CkcResponse(
            payload = ckc,
            persistent = true,
            serverStatus = resp.status,
        )
    }

    // ---- subPlaybackDispatch dispatch ---------------------------------------------------

    private class DispatchAttempt(val doc: Map<String, Any?>, val status: Int, val packet: ByteArray)

    private suspend fun requestDispatchDocument(adamId: String, bootstrap: Boolean): DispatchAttempt {
        val dsid = dsidULong()
        val guid = effectiveGUID()
        val mid18 = machineIdForGUID(guid)
        val profileData = runtime.profile.profileData
        for (attempt in 0 until 2) {
            val pkt = generateSbsync(
                dsid.toLong(), SyncTypeTrack, profileData, mid18, SBSyncOptions(Bootstrap = bootstrap),
            )
            val body = try {
                BuildDispatchBody(guid, adamId, pkt, ByteArray(0))
            } catch (e: Exception) {
                throw FairPlayException(
                    FairPlayErrorCode.INVALID_REQUEST,
                    "amcore: build subPlaybackDispatch body: ${e.message ?: e::class.simpleName}",
                    cause = e,
                )
            }
            val headers = linkedMapOf(
                "Content-Type" to "application/x-apple-plist",
                "Accept" to "*/*",
            )
            val resp = storeRequest("POST", dispatchUrl, headers, body, "subPlaybackDispatch")
            if (resp.status != 200) throw httpStatusError("subPlaybackDispatch", resp.status, resp.headers)
            val doc = try {
                decodeWindowsPlaybackResponse(resp.body)
            } catch (e: Exception) {
                throw FairPlayException(
                    FairPlayErrorCode.INVALID_REQUEST,
                    "amcore: decode subPlaybackDispatch reply: ${e.message ?: e::class.simpleName}",
                    serverStatus = resp.status,
                    cause = e,
                )
            }
            if (attempt == 0 && IsAMDClockRetryable(doc)) continue
            return DispatchAttempt(doc, resp.status, pkt)
        }
        throw FairPlayException(FairPlayErrorCode.NETWORK_ERROR, "amcore: subPlaybackDispatch exhausted retries")
    }

    /**
     * Dispatches a track via signed subPlaybackDispatch (syncType=302 track sbsync), refreshing the
     * sbsync and retrying once on an AMD clock-synchronization refusal. Returns rich dispatch data:
     * title, master HLS URL, inline CKC, Classic assets and the subscription key bag. A Classic-only
     * response succeeds with an empty [StoreDispatchResult.masterUrl].
     */
    suspend fun dispatchTrack(adamId: String, bootstrap: Boolean = false): StoreDispatchResult {
        val id = adamId.trim()
        if (id.isEmpty()) {
            throw FairPlayException(FairPlayErrorCode.INVALID_REQUEST, "amcore: empty adamID")
        }
        val att = requestDispatchDocument(id, bootstrap)
        val assets = ExtractClassicAssets(att.doc)
        val subKeyBag = DispatchSubKeyBag(att.doc)
        if (subKeyBag != null && subKeyBag.isNotEmpty() && !classicSeedContext.hasAccountMaterial()) {
            bindClassicSeedContext(classicSeedContext, subKeyBag, att.packet)
        }

        var masterUrl: String
        try {
            masterUrl = DispatchPlaylistURL(att.doc)
        } catch (e: Exception) {
            if (isDeviceLimitDoc(att.doc)) {
                throw FairPlayException(
                    FairPlayErrorCode.DEVICE_LIMIT_REACHED,
                    "${ErrDeviceLimitReached().message}: subPlaybackDispatch ${e.message ?: ""}".trim(),
                    serverStatus = att.status,
                    cause = e,
                )
            }
            val sf = classifySessionFailure(att.status, att.doc)
            if (sf != null) {
                throw FairPlayException(
                    FairPlayErrorCode.SESSION_EXPIRED,
                    "${ErrSessionExpired().message}: ${FormatDispatchFailure(att.doc, sf.reason)}",
                    serverStatus = att.status,
                    cause = e,
                )
            }
            if (isRegionalRefusalDoc(att.doc)) {
                throw FairPlayException(
                    FairPlayErrorCode.REGIONAL_UNAVAILABLE,
                    "amcore: ${FormatDispatchFailure(att.doc, e.message ?: "")}",
                    serverStatus = att.status,
                    cause = e,
                )
            }
            if (assets.isEmpty()) {
                val rawMsg = e.message ?: "subPlaybackDispatch returned no playlist URL"
                if (e is FairPlayError && e.kind == FairPlayErrorKind.NO_HLS_PLAYLIST &&
                    DiagnoseDispatchDocument(att.doc) == null
                ) {
                    throw FairPlayException(FairPlayErrorCode.INVALID_REQUEST, "amcore: $rawMsg", serverStatus = att.status, cause = e)
                }
                val msg = "amcore: ${FormatDispatchFailure(att.doc, rawMsg)}"
                throw FairPlayException(storeRejectionCode(att.doc, ""), msg, serverStatus = att.status, cause = e)
            }
            masterUrl = ""
        }
        val inline = try {
            DispatchCKC(att.doc)
        } catch (_: Exception) {
            null
        }
        return StoreDispatchResult(
            masterUrl = masterUrl,
            inlineCkc = inline,
            title = extractTrackTitle(att.doc),
            raw = att.doc,
            sbsyncPacket = att.packet,
            classicAssets = assets,
            subKeyBag = subKeyBag,
        )
    }

    /** Maps a rich dispatch onto the engine's [FairPlayDispatchResult] carrier. */
    suspend fun dispatchForEngine(request: FairPlayDispatchRequest, bootstrap: Boolean = false): FairPlayDispatchResult {
        val keySystem = request.keySystem.ifBlank { ContentKeyDescriptor.KEY_SYSTEM_FPS }
        if (keySystem != ContentKeyDescriptor.KEY_SYSTEM_FPS && keySystem != ContentKeyDescriptor.KEY_SYSTEM_FPS_EXT) {
            throw FairPlayException(
                FairPlayErrorCode.UNSUPPORTED_KEY_SYSTEM,
                "FairPlay dispatch does not support key system $keySystem.",
            )
        }
        val res = dispatchTrack(request.adamId, bootstrap)
        val persistent = request.persistent
        return FairPlayDispatchResult(
            playlistUrl = res.masterUrl,
            licenseUrl = fpsUrl,
            keySystem = keySystem,
            persistent = persistent,
            licenseInfo = FairPlayLicenseInfo(
                keyUri = "",
                adamId = request.adamId.trim(),
                keySystem = keySystem,
                persistent = persistent,
                offlineAllowed = persistent,
                accountId = request.accountId,
                storefront = request.storefront.ifEmpty { session.storefront },
            ),
        )
    }

    suspend fun dispatch(request: FairPlayDispatchRequest): FairPlayDispatchResult = dispatchForEngine(request)

    /** Binds Classic account fields from a subPlaybackDispatch subKeyBag, mirroring `bindClassicSeedFromSubKeyBag`. */
    fun bindClassicSeedContext(ctx: ClassicSeedContext, subKeyBag: ByteArray, sbsyncPacket: ByteArray): Boolean {
        if (ctx.hasAccountMaterial()) return false
        return try {
            val dsid = dsidULong()
            val guid = effectiveGUID()
            val mid18 = MachineID18FromGUID(guid)
            val decoded = DecryptSBSync(sbsyncPacket, dsid.toLong(), mid18)
            if (!decoded.MACOK) return false
            val profile = runtime.profile
            if (profile.profileData.size != 60) return false
            ctx.bindSubKeyBag(
                subKeyBag, decoded.Plaintext, dsid, mid18, profile.metadata.androidId, profile.profileData,
            )
        } catch (_: Exception) {
            false
        }
    }

    // ---- lease renewal -----------------------------------------------------------------

    /**
     * Requests a lease action (`lease-renew`, `lease-start`, ...) via JSON subPlaybackDispatch
     * with a fresh syncType=308 sbsync packet. AMD clock refusals are retried once with a fresh
     * packet. Validates m-allowed/failureType/leaseDurationInSeconds and the existing diagnostics.
     */
    suspend fun requestLease(actionInput: String, guidInput: String = effectiveGUID(), adamId: String = ""): StoreLeaseResult {
        val action = actionInput.trim()
        if (action.isEmpty()) {
            throw FairPlayException(FairPlayErrorCode.INVALID_REQUEST, "amcore: empty lease action")
        }
        val dsid = dsidULong()
        val guid = guidInput.trim().ifEmpty { effectiveGUID() }
        val mid18 = machineIdForGUID(guid)
        val profileData = runtime.profile.profileData
        for (attempt in 0 until 2) {
            val pkt = generateSbsync(dsid.toLong(), SyncTypeLease, profileData, mid18, SBSyncOptions())
            val trimmedAdam = adamId.trim()
            val body = buildJsonObject {
                put("action", action)
                put("guid", guid)
                if (trimmedAdam.isNotEmpty()) {
                    val numeric = trimmedAdam.toLongOrNull()
                    if (numeric != null) put("salableAdamId", numeric) else put("salableAdamId", trimmedAdam)
                }
                put("sbsync", base64StdEncode(pkt))
            }.toString().encodeToByteArray()
            val headers = linkedMapOf(
                "Content-Type" to "application/json",
                "Accept" to "*/*",
            )
            val op = "subPlaybackDispatch $action"
            val resp = storeRequest("POST", dispatchUrl, headers, body, op)
            if (resp.status != 200) throw httpStatusError(op, resp.status, resp.headers)
            val doc = try {
                decodeWindowsPlaybackResponse(resp.body)
            } catch (e: Exception) {
                throw FairPlayException(
                    FairPlayErrorCode.INVALID_REQUEST,
                    "amcore: decode subPlaybackDispatch $action reply: ${e.message ?: e::class.simpleName}",
                    serverStatus = resp.status,
                    cause = e,
                )
            }
            if (attempt == 0 && IsAMDClockRetryable(doc)) continue

            if (isDeviceLimitDoc(doc)) {
                throw FairPlayException(
                    FairPlayErrorCode.DEVICE_LIMIT_REACHED,
                    "${ErrDeviceLimitReached().message}: subPlaybackDispatch $action",
                    serverStatus = resp.status,
                )
            }
            classifySessionFailure(200, doc)?.let { sf ->
                throw FairPlayException(
                    FairPlayErrorCode.SESSION_EXPIRED,
                    "${ErrSessionExpired().message}: subPlaybackDispatch $action ${sf.reason}",
                    serverStatus = resp.status,
                )
            }
            val rawAllowed = doc["m-allowed"]
            val hasAllowed = rawAllowed is Boolean
            val mAllowed = rawAllowed as? Boolean
            val failureType = cleanCodeValue(doc["failureType"])
            if (failureType.isNotEmpty() || (hasAllowed && mAllowed == false)) {
                val msg = "amcore: $action (${FormatDispatchFailure(doc, "subPlaybackDispatch $action rejected")})"
                throw FairPlayException(storeRejectionCode(doc, failureType), msg, serverStatus = resp.status)
            }
            val secs = positiveInt64(doc["leaseDurationInSeconds"])
            if (secs <= 0L) {
                throw FairPlayException(
                    FairPlayErrorCode.INVALID_REQUEST,
                    "amcore: subPlaybackDispatch $action returned no valid leaseDurationInSeconds",
                    serverStatus = resp.status,
                )
            }
            val offline = doc["offlineSlotAvailable"] as? Boolean
            val bag = DispatchSubKeyBag(doc)
            return StoreLeaseResult(
                durationSeconds = secs,
                offlineSlotAvailable = offline,
                subKeyBag = bag,
                raw = doc,
                sbsyncPacket = pkt,
            )
        }
        throw FairPlayException(FairPlayErrorCode.NETWORK_ERROR, "amcore: subPlaybackDispatch $action exhausted retries")
    }

    /**
     * Renews a FairPlay lease and returns metadata-only updated expiries. Only lease metadata
     * ([FairPlayLicenseInfo]) is persisted via the optional [FairPlayLeaseStore]; content keys are
     * never written here.
     */
    suspend fun renewLicense(info: FairPlayLicenseInfo): FairPlayLicenseInfo {
        val lease = requestLease("lease-renew", effectiveGUID(), info.adamId)
        val durationMs = if (lease.durationSeconds > Long.MAX_VALUE / 1000L) Long.MAX_VALUE else lease.durationSeconds * 1000L
        val now = nowMs()
        val expiresAt = if (now > Long.MAX_VALUE - durationMs) Long.MAX_VALUE else now + durationMs
        val buffer = minOf(FAIRPLAY_LEASE_RENEW_BUFFER_MS, durationMs / 2L)
        val renewalAfter = expiresAt - buffer
        val updated = info.copy(
            leaseExpiresAtEpochMs = expiresAt,
            renewalAfterEpochMs = renewalAfter,
        )
        leaseStore?.put(updated)
        return updated
    }

    suspend fun renewLease(info: FairPlayLicenseInfo): FairPlayLicenseInfo = renewLicense(info)

    // ---- small helpers -----------------------------------------------------------------

    private fun parseJsonMap(raw: ByteArray): Map<String, Any?>? {
        val element = Json.parseToJsonElement(raw.decodeToString().trim())
        if (element is JsonNull) return null
        val obj = element as? JsonObject ?: throw IllegalArgumentException("expected JSON object")
        @Suppress("UNCHECKED_CAST")
        return jsonToAny(obj) as Map<String, Any?>
    }

    private fun jsonToAny(element: JsonElement): Any? = when (element) {
        is JsonNull -> null
        is JsonObject -> LinkedHashMap<String, Any?>().also { out -> element.forEach { (k, v) -> out[k] = jsonToAny(v) } }
        is JsonArray -> element.map(::jsonToAny)
        is JsonPrimitive -> when {
            element.isString -> element.content
            element.booleanOrNull != null -> element.booleanOrNull
            else -> element.doubleOrNull ?: element.content
        }
    }

    private fun parseNullableIntStatus(v: Any?): Int? = when (v) {
        null -> null
        is Int -> v
        is Long -> v.toInt()
        is Short -> v.toInt()
        is Double -> {
            if (!v.isFinite() || v != kotlin.math.truncate(v) || v < Int.MIN_VALUE || v > Int.MAX_VALUE) {
                throw IllegalArgumentException("invalid status")
            }
            v.toInt()
        }
        is Float -> parseNullableIntStatus(v.toDouble())
        is String -> v.trim().toIntOrNull() ?: throw IllegalArgumentException("invalid status")
        else -> throw IllegalArgumentException("invalid status")
    }

    private fun cleanCodeValue(v: Any?): String = when (v) {
        null -> ""
        is Boolean -> ""
        is String -> v.trim()
        is Int -> v.toString()
        is Long -> v.toString()
        is Short -> v.toString()
        is ULong -> v.toString()
        is Double -> if (v.isFinite() && v == kotlin.math.truncate(v) &&
            v >= Long.MIN_VALUE.toDouble() && v <= Long.MAX_VALUE.toDouble()
        ) v.toLong().toString() else v.toString().trim()
        is Float -> cleanCodeValue(v.toDouble())
        else -> v.toString().trim()
    }

    private fun isRegionalRefusalDoc(doc: Map<String, Any?>?): Boolean {
        if (doc == null) return false
        for (k in listOf("failureType", "errorCode", "status")) {
            val v = doc[k] ?: continue
            if (v is Boolean) continue
            when (cleanCodeValue(v)) {
                "3076", "3077", "3046", "-1002" -> return true
            }
        }
        return false
    }

    private fun docCodeText(doc: Map<String, Any?>?, fallback: String): String {
        if (doc != null) {
            for (k in listOf("failureType", "errorCode", "status")) {
                val t = cleanCodeValue(doc[k])
                if (t.isNotEmpty() && t != "0") return t
            }
        }
        return fallback
    }

    private fun storeRejectionCode(doc: Map<String, Any?>?, fallbackCode: String): FairPlayErrorCode {
        if (isDeviceLimitDoc(doc)) return FairPlayErrorCode.DEVICE_LIMIT_REACHED
        if (classifySessionFailure(200, doc) != null) return FairPlayErrorCode.SESSION_EXPIRED
        if (isRegionalRefusalDoc(doc)) return FairPlayErrorCode.REGIONAL_UNAVAILABLE
        val code = docCodeText(doc, fallbackCode)
        if (code == "5113") return FairPlayErrorCode.SUBSCRIPTION_INACTIVE
        return FairPlayErrorCode.LICENSE_DENIED
    }

    private fun positiveInt64(v: Any?): Long = when (v) {
        is Number -> {
            val d = v.toDouble()
            if (d.isFinite() && d > 0.0) v.toLong() else 0L
        }
        is String -> v.trim().toLongOrNull()?.takeIf { it > 0L } ?: 0L
        else -> 0L
    }

    private fun extractTrackTitle(doc: Map<String, Any?>): String {
        val list = doc["songList"] as? List<*> ?: emptyList<Any?>()
        val item = list.firstOrNull() as? Map<*, *>
        val meta = item?.get("metadata") as? Map<*, *>
        var assetMeta: Map<*, *>? = null
        val rawAssets = item?.get("assets") as? List<*>
        if (rawAssets != null) {
            for (rawAsset in rawAssets) {
                val am = rawAsset as? Map<*, *> ?: continue
                val m = am["metadata"] as? Map<*, *>
                if (m != null && m.isNotEmpty()) {
                    assetMeta = m
                    break
                }
            }
        }
        for (container in listOf(meta, assetMeta, item, doc)) {
            if (container == null) continue
            for (k in listOf("itemName", "songName", "name", "title")) {
                val s = container[k] as? String
                if (s != null && s.trim().isNotEmpty()) return s.trim()
            }
        }
        return ""
    }
}
