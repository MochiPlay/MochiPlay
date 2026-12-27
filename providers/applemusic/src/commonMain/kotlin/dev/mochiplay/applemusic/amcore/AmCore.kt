package dev.mochiplay.applemusic.amcore

import dev.mochiplay.applemusic.account.StoreSession
import dev.mochiplay.applemusic.ampapi.AmpClient
import dev.mochiplay.applemusic.classic.ClassicAssetPort
import dev.mochiplay.applemusic.classic.UnconfiguredClassicAssetPort
import dev.mochiplay.applemusic.fairplay.FairPlayRegistry
import dev.mochiplay.applemusic.playback.HintStore
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Clock

enum class AccountHealthStatus {
    HEALTHY,
    TOKEN_EXPIRING,
    REAUTH_REQUIRED,
    SUBSCRIPTION_INACTIVE,
    RATE_LIMITED,
}

data class AccountHealth(
    val accountId: String,
    val status: AccountHealthStatus = AccountHealthStatus.HEALTHY,
    val detail: String = "",
    val checkedAtEpochMs: Long = Clock.System.now().toEpochMilliseconds(),
)

/** Per-job cross-region suspension scope (`amcore/cross_region.go`). */
class CrossRegionScope {
    private val lock = Mutex()
    private val suspended = mutableSetOf<String>()

    suspend fun suspendRegion(storefront: String) = lock.withLock {
        suspended.add(storefront.trim().lowercase())
    }

    suspend fun isSuspended(storefront: String): Boolean = lock.withLock {
        storefront.trim().lowercase() in suspended
    }
}

/** Simple TTL cache for master playlists (`amcore/m3u8cache.go`). */
class M3u8Cache(
    private val maxEntries: Int = 512,
    private val ttlMs: Long = 15L * 60L * 1000L,
) {
    private data class Entry(val body: String, val expiresAtMs: Long)

    private val lock = Mutex()
    private val entries = LinkedHashMap<String, Entry>(maxEntries, 0.75f, true)

    suspend fun get(key: String): String? = lock.withLock {
        val e = entries[key] ?: return@withLock null
        if (Clock.System.now().toEpochMilliseconds() >= e.expiresAtMs) {
            entries.remove(key)
            return@withLock null
        }
        e.body
    }

    suspend fun put(key: String, body: String) = lock.withLock {
        entries[key] = Entry(body, Clock.System.now().toEpochMilliseconds() + ttlMs)
        while (entries.size > maxEntries) {
            val eldest = entries.keys.firstOrNull() ?: break
            entries.remove(eldest)
        }
    }

    suspend fun clear() = lock.withLock { entries.clear() }
}

/** Lease tracking for single-account interactive playback (`amcore/lease.go`). */
data class PlaybackLease(
    val id: String,
    val accountId: String,
    val storefront: String,
    val acquiredAtEpochMs: Long = Clock.System.now().toEpochMilliseconds(),
)

/**
 * Single-account AMCore client wrapping AMP API, playlist cache, hints, and pluggable DRM/Classic ports.
 * Mirrors `amcore/client.go`.
 */
class AmCoreClient(
    val accountId: String,
    val storefront: String,
    val amp: AmpClient,
    val fairPlay: FairPlayRegistry = FairPlayRegistry(),
    val classic: ClassicAssetPort = UnconfiguredClassicAssetPort,
    val hints: HintStore = HintStore(),
    val m3u8Cache: M3u8Cache = M3u8Cache(),
) {
    var health: AccountHealth = AccountHealth(accountId)
        private set

    fun updateHealth(status: AccountHealthStatus, detail: String = "") {
        health = AccountHealth(accountId, status, detail)
    }

    fun close() {
        fairPlay.reset()
    }
}

/**
 * Multi-account AMCore manager coordinating accounts, pinned playback bindings, and leases.
 * Mirrors `amcore/manager.go`.
 */
class AmCoreManager {
    private val lock = Mutex()
    private val clients = linkedMapOf<String, AmCoreClient>()
    private val sessions = linkedMapOf<String, StoreSession>()
    private var activeAccountId: String = ""

    suspend fun registerAccount(session: StoreSession, client: AmCoreClient, makeActive: Boolean = false) = lock.withLock {
        sessions[session.accountId] = session
        clients[session.accountId] = client
        if (makeActive || activeAccountId.isEmpty()) activeAccountId = session.accountId
    }

    suspend fun removeAccount(accountId: String) = lock.withLock {
        clients.remove(accountId)?.close()
        sessions.remove(accountId)
        if (activeAccountId == accountId) activeAccountId = clients.keys.firstOrNull().orEmpty()
    }

    suspend fun activeClient(): AmCoreClient? = lock.withLock { clients[activeAccountId] }

    suspend fun client(accountId: String): AmCoreClient? = lock.withLock {
        if (accountId.isBlank()) clients[activeAccountId] else clients[accountId]
    }

    suspend fun accounts(): Map<String, StoreSession> = lock.withLock { sessions.toMap() }

    suspend fun switchActive(accountId: String): Boolean = lock.withLock {
        if (accountId !in clients) return@withLock false
        activeAccountId = accountId
        true
    }

    suspend fun closeAll() = lock.withLock {
        clients.values.forEach { it.close() }
        clients.clear()
        sessions.clear()
        activeAccountId = ""
    }
}
