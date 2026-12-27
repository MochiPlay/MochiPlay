package dev.mochiplay.applemusic.account

import dev.mochiplay.applemusic.fairplay.GenerateSBSync
import dev.mochiplay.applemusic.internal.http.AmHttpClient
import dev.mochiplay.applemusic.internal.http.createDefaultAmHttpClient

/**
 * Glue adapters binding the concurrently ported concrete SAP (Sap.kt) and FairPlay sbsync
 * (fairplay/Sbsync.kt) implementations to the small ports used by WindowsSession.kt.
 * They are intentionally separate from the port definitions so the session logic stays
 * isolated and testable with fakes.
 */

/** Wraps a ported [SAPSession] as a [WindowsSapSession] (ready + base64Sign). */
fun sapAsWindowsSession(sap: SAPSession): WindowsSapSession = object : WindowsSapSession {
    override fun isReady(): Boolean = sap.ready()
    override suspend fun base64Sign(body: ByteArray): String = sap.base64Sign(body)
}

/**
 * Opens a SAP session through the ported `openSAPSession(http, bag, headers, platform, deviceType)`.
 * Use as `WindowsSapOpener` for `loginWindowsStoreWithPET` / `establishWindowsSession`, and in
 * `WindowsStoreClientOptions.sapOpener` for [WindowsStoreRuntime.ensureSAP].
 */
fun sapHttpOpener(http: AmHttpClient): WindowsSapOpener = WindowsSapOpener { request ->
    sapAsWindowsSession(
        openSAPSession(http, request.bag.toAnyMap(), request.headers, request.platform, request.deviceType),
    )
}

/** Adapts the ported `fairplay.GenerateSBSync` to [WindowsSbsyncGenerator]. */
fun fairplaySbsyncGenerator(): WindowsSbsyncGenerator = WindowsSbsyncGenerator { dsid, syncType, profileData, machineId18 ->
    GenerateSBSync(dsid.toLong(), syncType.toInt(), profileData, machineId18)
}

/** Concrete Windows ADI provisioner: forwards start/finish URLs to [provisionWindowsDevice]. */
fun defaultWindowsProvisioner(http: AmHttpClient? = null): WindowsProfileProvisioner = WindowsProfileProvisioner { request ->
    provisionWindowsDevice(
        http,
        WindowsProvisionOptions(nowMs = request.nowMs, startUrl = request.startUrl, finishUrl = request.finishUrl),
    )
}

/**
 * Fills only the null ports of [WindowsSessionDependencies] with concrete adapters bound to
 * [http]. Explicit fakes (custom SAP opener, sbsync generator or provisioner) are kept verbatim.
 */
fun WindowsSessionDependencies.withDefaultPorts(http: AmHttpClient?): WindowsSessionDependencies {
    if (sapOpener != null && fairplay != null && provisioner != null) return this
    return copy(
        sapOpener = sapOpener ?: sapHttpOpener(http ?: createDefaultAmHttpClient()),
        fairplay = fairplay ?: fairplaySbsyncGenerator(),
        provisioner = provisioner ?: defaultWindowsProvisioner(http),
    )
}

/** Ready-to-use dependencies with concrete SAP, FairPlay sbsync and Windows provisioning ports. */
fun defaultWindowsSessionDependencies(http: AmHttpClient? = null): WindowsSessionDependencies =
    WindowsSessionDependencies().withDefaultPorts(http)
