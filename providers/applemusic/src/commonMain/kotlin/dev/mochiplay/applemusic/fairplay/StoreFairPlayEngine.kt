package dev.mochiplay.applemusic.fairplay

/**
 * Default capability set for the Store/network-backed FairPlay engine. Licenses are requested
 * with `offline: "true"` and lease renewal is available; key material itself is never persisted.
 */
val STORE_FAIRPLAY_CAPABILITIES: FairPlayCapabilities = FairPlayCapabilities(
    streamingLicense = true,
    persistentOfflineLicense = true,
    videoLicense = true,
    keyRotation = false,
    liveRadioKeys = false,
    supportedKeySystems = setOf(ContentKeyDescriptor.KEY_SYSTEM_FPS),
)

/**
 * Builds a concrete [PortedFairPlayEngine] backed by [StoreFairPlayClient]:
 * certificate provider (memory/disk/network cache), `/music/fps` license transport,
 * subPlaybackDispatch dispatch transport, and lease-renew handler. The engine identity is
 * derived from the runtime profile GUID/Android ID/device ID resources.
 */
fun storeBackedFairPlayEngine(
    client: StoreFairPlayClient,
    capabilities: FairPlayCapabilities = STORE_FAIRPLAY_CAPABILITIES,
    nowEpochSeconds: (() -> Long)? = null,
): PortedFairPlayEngine {
    val identity = client.deviceIdentity()
    val certificateProvider: suspend (String, Boolean) -> FairPlayCertificate = { _, forceRefresh ->
        client.fetchFairPlayCertificate(forceRefresh)
    }
    val dispatchTransport: suspend (FairPlayDispatchRequest) -> FairPlayDispatchResult = { request ->
        client.dispatchForEngine(request)
    }
    val renewHandler: suspend (FairPlayLicenseInfo) -> FairPlayLicenseInfo = { info ->
        client.renewLicense(info)
    }
    return if (nowEpochSeconds == null) {
        PortedFairPlayEngine(
            identity = identity,
            certificateProvider = certificateProvider,
            licenseTransport = client,
            dispatchTransport = dispatchTransport,
            renewHandler = renewHandler,
            capabilities = capabilities,
        )
    } else {
        PortedFairPlayEngine(
            identity = identity,
            certificateProvider = certificateProvider,
            licenseTransport = client,
            dispatchTransport = dispatchTransport,
            renewHandler = renewHandler,
            nowEpochSeconds = nowEpochSeconds,
            capabilities = capabilities,
        )
    }
}
