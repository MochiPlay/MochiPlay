package dev.mochiplay.applemusic.fairplay

import dev.mochiplay.applemusic.internal.platform.amCurrentTimeMillis
import dev.mochiplay.applemusic.internal.platform.ConcurrentMap

import dev.mochiplay.applemusic.amcore.KeyMaterial
import dev.mochiplay.applemusic.amcore.unwrapCKCKeyMaterial

/**
 * Callback-based license endpoint used by [PortedFairPlayEngine]. Implementations perform the
 * authorized server exchange; this engine never invents a license response.
 */
fun interface FairPlayLicenseTransport {
    suspend fun acquireLicense(
        descriptor: ContentKeyDescriptor,
        challenge: SpcChallenge,
        accountId: String,
        storefront: String,
    ): CkcResponse
}

/**
 * FairPlay Streaming engine backed by the ported SPC/SPC-v3, CKC, KBSync/SBSync and content-key
 * primitives. It is configured by a caller-supplied Android [DeviceIdentity] (never a built-in
 * credential) plus host-provided certificate/license/dispatch transports.

 * [createSpcChallenge] builds and self-verifies the SPC locally. [acquireLicense] delegates the
 * network exchange and then unwraps/validates the CKC against the session materials retained for
 * that SPC. [unwrapLicense] / [decryptSample] expose the validated content key to the local
 * in-process playback/decrypt pipeline only; public [FairPlayLicenseInfo] metadata never contains it.
 */
class PortedFairPlayEngine(
    val identity: DeviceIdentity? = null,
    private val defaultCertificate: FairPlayCertificate? = null,
    private val certificateProvider: (suspend (accountId: String, forceRefresh: Boolean) -> FairPlayCertificate)? = null,
    private val licenseTransport: FairPlayLicenseTransport? = null,
    private val dispatchTransport: (suspend (FairPlayDispatchRequest) -> FairPlayDispatchResult)? = null,
    private val renewHandler: (suspend (FairPlayLicenseInfo) -> FairPlayLicenseInfo)? = null,
    private val nowEpochSeconds: () -> Long = { amCurrentTimeMillis() / 1000L },
    override val capabilities: FairPlayCapabilities = FairPlayCapabilities(
        streamingLicense = true,
        persistentOfflineLicense = false,
        videoLicense = true,
        keyRotation = false,
        liveRadioKeys = false,
        supportedKeySystems = setOf(ContentKeyDescriptor.KEY_SYSTEM_FPS),
    ),
) : FairPlayEngine {

    private data class Issued(
        val keyUri: String,
        val adamId: String,
        val accountId: String,
        val artifact: SPCArtifact,
        var material: KeyMaterial? = null,
    )

    private val issued = ConcurrentMap<String, Issued>()

    private fun slotKey(accountId: String, adamId: String, keyUri: String): String =
        "$accountId\u0000$adamId\u0000$keyUri"

    override fun isConfigured(): Boolean = identity != null

    private fun requireConfigured() {
        if (!isConfigured()) throw FairPlayException(
            FairPlayErrorCode.NOT_CONFIGURED,
            "No device identity is configured for the ported FairPlay engine.",
        )
    }

    override suspend fun fetchCertificate(accountId: String, forceRefresh: Boolean): FairPlayCertificate {
        requireConfigured()
        if (!forceRefresh && defaultCertificate != null) return defaultCertificate
        certificateProvider?.let { return it(accountId, forceRefresh) }
        defaultCertificate?.let { return it }
        throw FairPlayException(
            FairPlayErrorCode.CERTIFICATE_UNAVAILABLE,
            "No FairPlay application certificate provider is configured.",
        )
    }

    override suspend fun createSpcChallenge(
        descriptor: ContentKeyDescriptor,
        certificate: FairPlayCertificate,
    ): SpcChallenge {
        requireConfigured()
        if (descriptor.keyUri.isBlank()) throw FairPlayException(
            FairPlayErrorCode.INVALID_REQUEST,
            "FairPlay key URI must not be empty.",
        )
        if (certificate.data.isEmpty()) throw FairPlayException(
            FairPlayErrorCode.CERTIFICATE_UNAVAILABLE,
            "FairPlay certificate is empty.",
        )
        val adamId = descriptor.adamId.trim().toLongOrNull() ?: 0L
        val artifact = try {
            BuildSPC(
                SPCRequest(
                    CertDER = certificate.data,
                    KeyURI = descriptor.keyUri,
                    AdamID = adamId,
                    Now = nowEpochSeconds(),
                    ContainerVersion = if (certificate.version >= 3) 3 else 0,
                ),
            )
        } catch (e: FairPlayException) {
            throw e
        } catch (e: Exception) {
            throw FairPlayException(
                FairPlayErrorCode.INVALID_REQUEST,
                "SPC generation failed: ${e.message ?: e::class.simpleName}",
                cause = e,
            )
        }
        val accountKey = descriptor.assetId.ifBlank { descriptor.keyUri }
        issued[slotKey("", descriptor.adamId, descriptor.keyUri)] = Issued(
            keyUri = descriptor.keyUri,
            adamId = descriptor.adamId,
            accountId = "",
            artifact = artifact,
        )
        issued[slotKey("", accountKey, descriptor.keyUri)]?.let { /* keep exact descriptor slot */ }
        return SpcChallenge(
            payload = artifact.Data,
            assetId = descriptor.assetId,
            keyUri = descriptor.keyUri,
            certificateVersion = certificate.version,
        )
    }

    /** Returns the session materials retained for the last SPC produced for [descriptor], if any. */
    fun materialsFor(accountId: String, descriptor: ContentKeyDescriptor): SPCMaterials? =
        issued[slotKey(accountId, descriptor.adamId, descriptor.keyUri)]?.artifact?.Materials
            ?: issued[slotKey(accountId, descriptor.assetId.ifBlank { descriptor.keyUri }, descriptor.keyUri)]?.artifact?.Materials
            ?: issued[slotKey("", descriptor.adamId, descriptor.keyUri)]?.artifact?.Materials
            ?: issued.values.lastOrNull {
                it.keyUri == descriptor.keyUri && (descriptor.assetId.isBlank() || it.adamId == descriptor.assetId)
            }?.artifact?.Materials

    override suspend fun acquireLicense(
        descriptor: ContentKeyDescriptor,
        challenge: SpcChallenge,
        accountId: String,
        storefront: String,
    ): CkcResponse {
        requireConfigured()
        val transport = licenseTransport ?: throw FairPlayException(
            FairPlayErrorCode.NOT_CONFIGURED,
            "No FairPlay license transport is configured.",
        )
        val response = try {
            transport.acquireLicense(descriptor, challenge, accountId, storefront)
        } catch (e: FairPlayException) {
            throw e
        } catch (e: Exception) {
            throw FairPlayException(
                FairPlayErrorCode.NETWORK_ERROR,
                "FairPlay license request failed: ${e.message ?: e::class.simpleName}",
                cause = e,
            )
        }
        when (response.serverStatus) {
            401 -> throw FairPlayException(FairPlayErrorCode.SESSION_EXPIRED, "License server rejected the session.", 401)
            403 -> throw FairPlayException(FairPlayErrorCode.LICENSE_DENIED, "License server denied the request.", 403)
            503 -> throw FairPlayException(FairPlayErrorCode.NETWORK_ERROR, "License server is unavailable.", 503)
        }
        if (response.serverStatus >= 400) {
            throw FairPlayException(
                FairPlayErrorCode.LICENSE_DENIED,
                "License server returned HTTP ${response.serverStatus}.",
                response.serverStatus,
            )
        }
        if (response.payload.isNotEmpty()) {
            val slot = issued.keys.firstOrNull { key ->
                val it = issued[key] ?: return@firstOrNull false
                it.keyUri == (descriptor.keyUri.ifBlank { challenge.keyUri }) &&
                    (accountId.isBlank() || it.accountId.isBlank() || it.accountId == accountId) &&
                    (descriptor.adamId.isBlank() || it.adamId == descriptor.adamId)
            }
            val entry = slot?.let { issued[it] } ?: throw FairPlayException(
                FairPlayErrorCode.INVALID_REQUEST,
                "No SPC session materials are retained for this license request.",
            )
            if (entry.accountId.isBlank()) {
                // Re-key the entry under the real account so releaseLicenses can isolate accounts.
                val key = slotKey(accountId, entry.adamId, entry.keyUri)
                issued.remove(slot)
                issued[key] = entry.copy(accountId = accountId)
            }
            val materials = entry.artifact.Materials
            try {
                val material = unwrapCKCKeyMaterial(
                    response.payload,
                    materials.R1,
                    materials.AntiReplaySeed,
                    materials.SK,
                    entry.keyUri,
                )
                entry.material = material
                val key = slotKey(accountId, entry.adamId, entry.keyUri)
                issued[key]?.material = material
            } catch (e: Exception) {
                throw FairPlayException(
                    FairPlayErrorCode.INVALID_REQUEST,
                    "CKC response could not be validated: ${e.message ?: e::class.simpleName}",
                    cause = e,
                )
            }
        }
        return response
    }

    /**
     * Validates a CKC response against retained SPC materials and returns the in-process key
     * material. Callers outside the playback pipeline must not persist or disclose it.
     */
    fun unwrapLicense(
        descriptor: ContentKeyDescriptor,
        response: CkcResponse,
        accountId: String = "",
        challenge: SpcChallenge? = null,
    ): KeyMaterial {
        val keyUri = descriptor.keyUri.ifBlank { challenge?.keyUri.orEmpty() }
        val entry = issued.values.lastOrNull {
            it.keyUri == keyUri && (accountId.isBlank() || it.accountId.isBlank() || it.accountId == accountId)
        } ?: throw FairPlayException(
            FairPlayErrorCode.INVALID_REQUEST,
            "No SPC session materials are retained for this license.",
        )
        entry.material?.let { return it.clone() }
        if (response.payload.isEmpty()) throw FairPlayException(
            FairPlayErrorCode.LICENSE_DENIED,
            "License response contains no CKC payload.",
            response.serverStatus.takeIf { it != 0 },
        )
        val materials = entry.artifact.Materials
        val material = try {
            unwrapCKCKeyMaterial(response.payload, materials.R1, materials.AntiReplaySeed, materials.SK, entry.keyUri)
        } catch (e: Exception) {
            throw FairPlayException(
                FairPlayErrorCode.INVALID_REQUEST,
                "CKC response could not be unwrapped: ${e.message ?: e::class.simpleName}",
                cause = e,
            )
        }
        entry.material = material
        return material.clone()
    }

    /**
     * Decrypts the 16-byte-aligned prefix of an encrypted sample in place using the validated key
     * for [descriptor]. A shorter trailing fragment is left unchanged.
     */
    fun decryptSample(descriptor: ContentKeyDescriptor, sample: ByteArray, accountId: String = ""): Boolean {
        val entry = issued.values.lastOrNull {
            it.keyUri == descriptor.keyUri && (accountId.isBlank() || it.accountId.isBlank() || it.accountId == accountId)
        } ?: return false
        val material = entry.material ?: return false
        material.key.decryptSample(sample)
        return true
    }

    override suspend fun dispatch(request: FairPlayDispatchRequest): FairPlayDispatchResult {
        requireConfigured()
        val handler = dispatchTransport ?: throw FairPlayException(
            FairPlayErrorCode.NOT_CONFIGURED,
            "No FairPlay dispatch transport is configured.",
        )
        return try {
            handler(request)
        } catch (e: FairPlayException) {
            throw e
        } catch (e: Exception) {
            throw FairPlayException(
                FairPlayErrorCode.NETWORK_ERROR,
                "FairPlay dispatch failed: ${e.message ?: e::class.simpleName}",
                cause = e,
            )
        }
    }

    override suspend fun renewLicense(info: FairPlayLicenseInfo): FairPlayLicenseInfo {
        requireConfigured()
        val renew = renewHandler ?: throw FairPlayException(
            FairPlayErrorCode.NOT_CONFIGURED,
            "No FairPlay lease renewal transport is configured.",
        )
        return renew(info)
    }

    override suspend fun releaseLicenses(accountId: String, adamId: String?) {
        val toRemove = ArrayList<String>()
        for (entry in issued.entries) {
            val value = entry.value
            val accountMatches = value.accountId == accountId || value.accountId.isBlank()
            val trackMatches = adamId == null || value.adamId == adamId || value.keyUri == adamId
            if (accountMatches && trackMatches) {
                value.material = null
                toRemove.add(entry.key)
            }
        }
        toRemove.forEach { issued.remove(it) }
    }

    override fun close() {
        issued.clear()
    }
}

/**
 * FairPlay playback port descriptor. The actual hardware-protected DRM session lives in the host
 * player (for example Media3/ExoPlayer); this port validates dispatch metadata and hands it over
 * without exposing key material.
 */
class FairPlayProtectedPlaybackPort(
    override val supportedKeySystems: Set<String> = setOf(
        ContentKeyDescriptor.KEY_SYSTEM_FPS,
        ContentKeyDescriptor.KEY_SYSTEM_FPS_EXT,
    ),
) : ProtectedPlaybackPort {
    override suspend fun prepare(
        dispatch: FairPlayDispatchResult,
        licenseCallback: FairPlayLicenseCallback,
    ): PreparedProtectedStream {
        if (!canHandle(dispatch)) throw FairPlayException(
            FairPlayErrorCode.UNSUPPORTED_KEY_SYSTEM,
            "Playback port does not support key system ${dispatch.keySystem}.",
        )
        if (dispatch.playlistUrl.isBlank()) throw FairPlayException(
            FairPlayErrorCode.INVALID_REQUEST,
            "Protected stream dispatch has no playlist URL.",
        )
        return PreparedProtectedStream(
            streamUrl = dispatch.playlistUrl,
            mimeType = "application/x-mpegURL",
            headers = dispatch.headers.toMap(),
            licenseUrl = dispatch.licenseUrl,
            keySystem = dispatch.keySystem,
            drmSessionTag = dispatch.keySystem + ":" + dispatch.playlistUrl.hashCode().toUInt().toString(16),
        )
    }
}

/**
 * Installs [engine] and the port-backed playback port into a registry. Because the registry is
 * owned by [dev.mochiplay.applemusic.amcore.AmCoreClient.fairPlay], this is the single call needed
 * to register both on the client.
 */
fun FairPlayRegistry.installPortedFairPlay(
    engine: PortedFairPlayEngine,
    playbackPort: ProtectedPlaybackPort = FairPlayProtectedPlaybackPort(),
    leaseStore: FairPlayLeaseStore = InMemoryFairPlayLeaseStore(),
): FairPlayRegistry {
    this.engine = engine
    this.playbackPort = playbackPort
    this.leaseStore = leaseStore
    return this
}

fun FairPlayRegistry.registerPortedFairPlay(
    engine: PortedFairPlayEngine,
    playbackPort: ProtectedPlaybackPort = FairPlayProtectedPlaybackPort(),
    leaseStore: FairPlayLeaseStore = InMemoryFairPlayLeaseStore(),
): FairPlayRegistry = installPortedFairPlay(engine, playbackPort, leaseStore)
