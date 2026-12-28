package dev.mochiplay.applemusic.fairplay

import dev.mochiplay.applemusic.internal.platform.AmLock
import dev.mochiplay.applemusic.internal.platform.amCurrentTimeMillis
import dev.mochiplay.applemusic.internal.platform.amSynchronized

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

    private class Issued(
        val keyUri: String,
        val adamId: String,
        var accountId: String,
        val artifact: SPCArtifact,
        val createdAtEpochSeconds: Long,
        var material: KeyMaterial? = null,
    )

    private val lock = AmLock()
    private val issuedByChallenge = linkedMapOf<String, Issued>()

    private fun challengeKey(payload: ByteArray): String = hexEncode(sha256(payload))

    private fun pruneIssuedLocked(nowSeconds: Long = nowEpochSeconds()) {
        val iterator = issuedByChallenge.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next().value
            if (nowSeconds - entry.createdAtEpochSeconds >= MAX_ISSUED_TTL_SECONDS) {
                entry.material = null
                iterator.remove()
            }
        }
        while (issuedByChallenge.size > MAX_ISSUED_CHALLENGES) {
            val oldest = issuedByChallenge.keys.firstOrNull() ?: break
            issuedByChallenge.remove(oldest)?.material = null
        }
    }

    private fun matchesAccount(entry: Issued, accountId: String): Boolean =
        accountId.isBlank() || entry.accountId.isBlank() || entry.accountId == accountId

    private fun matchesDescriptor(entry: Issued, descriptor: ContentKeyDescriptor, keyUri: String, accountId: String): Boolean =
        entry.keyUri == keyUri &&
            matchesAccount(entry, accountId) &&
            (descriptor.adamId.isBlank() || entry.adamId == descriptor.adamId)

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
        val nowSec = nowEpochSeconds()
        val cKey = challengeKey(artifact.Data)
        amSynchronized(lock) {
            pruneIssuedLocked(nowSec)
            // Re-insert so the most recently issued SPC stays at the tail of the bounded LRU.
            issuedByChallenge.remove(cKey)
            issuedByChallenge[cKey] = Issued(
                keyUri = descriptor.keyUri,
                adamId = descriptor.adamId,
                accountId = "",
                artifact = artifact,
                createdAtEpochSeconds = nowSec,
            )
            pruneIssuedLocked(nowSec)
        }
        return SpcChallenge(
            payload = artifact.Data,
            assetId = descriptor.assetId,
            keyUri = descriptor.keyUri,
            certificateVersion = certificate.version,
        )
    }

    /** Returns the session materials retained for the last SPC produced for [descriptor], if any. */
    fun materialsFor(accountId: String, descriptor: ContentKeyDescriptor): SPCMaterials? = amSynchronized(lock) {
        pruneIssuedLocked()
        val assetId = descriptor.assetId.ifBlank { descriptor.keyUri }
        val entries = issuedByChallenge.values.toList()
        entries.lastOrNull { it.accountId == accountId && it.adamId == descriptor.adamId && it.keyUri == descriptor.keyUri }
            ?: entries.lastOrNull { it.accountId == accountId && it.adamId == assetId && it.keyUri == descriptor.keyUri }
            ?: entries.lastOrNull { it.accountId.isBlank() && it.adamId == descriptor.adamId && it.keyUri == descriptor.keyUri }
            ?: entries.lastOrNull {
                it.keyUri == descriptor.keyUri && (descriptor.assetId.isBlank() || it.adamId == descriptor.assetId)
            }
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
            val keyUri = descriptor.keyUri.ifBlank { challenge.keyUri }
            val cKey = challengeKey(challenge.payload)
            val entry = amSynchronized(lock) {
                pruneIssuedLocked()
                issuedByChallenge[cKey]?.takeIf {
                    matchesDescriptor(it, descriptor, keyUri, accountId)
                }?.also {
                    if (it.accountId.isBlank() && accountId.isNotBlank()) it.accountId = accountId
                }
            } ?: throw FairPlayException(
                FairPlayErrorCode.INVALID_REQUEST,
                "No SPC session materials are retained for this license request.",
            )
            val materials = entry.artifact.Materials
            try {
                val material = unwrapCKCKeyMaterial(
                    response.payload,
                    materials.R1,
                    materials.AntiReplaySeed,
                    materials.SK,
                    entry.keyUri,
                )
                amSynchronized(lock) { entry.material = material }
            } catch (e: Exception) {
                amSynchronized(lock) {
                    if (issuedByChallenge[cKey] === entry) {
                        issuedByChallenge.remove(cKey)?.material = null
                    }
                }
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
        val cKey = challenge?.let { challengeKey(it.payload) }
        val (entry, cached) = amSynchronized(lock) {
            pruneIssuedLocked()
            val matched = if (cKey != null) {
                issuedByChallenge[cKey]?.takeIf { matchesDescriptor(it, descriptor, keyUri, accountId) }
            } else {
                issuedByChallenge.values.toList().lastOrNull {
                    it.keyUri == keyUri && matchesAccount(it, accountId)
                }
            }
            matched to matched?.material?.clone()
        }
        if (entry == null) throw FairPlayException(
            FairPlayErrorCode.INVALID_REQUEST,
            "No SPC session materials are retained for this license.",
        )
        cached?.let { return it }
        if (response.payload.isEmpty()) throw FairPlayException(
            FairPlayErrorCode.LICENSE_DENIED,
            "License response contains no CKC payload.",
            response.serverStatus.takeIf { it != 0 },
        )
        val materials = entry.artifact.Materials
        val material = try {
            unwrapCKCKeyMaterial(response.payload, materials.R1, materials.AntiReplaySeed, materials.SK, entry.keyUri)
        } catch (e: Exception) {
            amSynchronized(lock) {
                if (cKey != null && issuedByChallenge[cKey] === entry) {
                    issuedByChallenge.remove(cKey)?.material = null
                }
            }
            throw FairPlayException(
                FairPlayErrorCode.INVALID_REQUEST,
                "CKC response could not be unwrapped: ${e.message ?: e::class.simpleName}",
                cause = e,
            )
        }
        amSynchronized(lock) {
            if (entry.accountId.isBlank() && accountId.isNotBlank()) entry.accountId = accountId
            entry.material = material
        }
        return material.clone()
    }

    /**
     * Decrypts the 16-byte-aligned prefix of an encrypted sample in place using the validated key
     * for [descriptor]. A shorter trailing fragment is left unchanged.
     */
    fun decryptSample(descriptor: ContentKeyDescriptor, sample: ByteArray, accountId: String = ""): Boolean {
        val material = amSynchronized(lock) {
            pruneIssuedLocked()
            issuedByChallenge.values.toList().lastOrNull {
                it.keyUri == descriptor.keyUri && matchesAccount(it, accountId)
            }?.material?.clone()
        } ?: return false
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
        amSynchronized(lock) {
            val iterator = issuedByChallenge.entries.iterator()
            while (iterator.hasNext()) {
                val value = iterator.next().value
                val accountMatches = accountId.isBlank() || value.accountId == accountId
                val trackMatches = adamId == null || value.adamId == adamId || value.keyUri == adamId
                if (accountMatches && trackMatches) {
                    value.material = null
                    iterator.remove()
                }
            }
        }
    }

    override fun close() {
        amSynchronized(lock) {
            issuedByChallenge.values.forEach { it.material = null }
            issuedByChallenge.clear()
        }
    }

    private companion object {
        const val MAX_ISSUED_CHALLENGES = 64
        const val MAX_ISSUED_TTL_SECONDS = 10 * 60L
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
