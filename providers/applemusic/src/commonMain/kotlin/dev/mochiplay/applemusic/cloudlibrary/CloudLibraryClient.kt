package dev.mochiplay.applemusic.cloudlibrary

import dev.mochiplay.applemusic.internal.http.AmRequest
import dev.mochiplay.applemusic.internal.http.AmResponse
import dev.mochiplay.applemusic.internal.http.currentRequestOptions
import dev.mochiplay.applemusic.internal.plist.PlistCodec
import dev.mochiplay.applemusic.internal.plist.PlistValue
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Clock

/** One requester per authorized account. The transport owns authorization and HTTP content decoding. */
fun interface CloudStoreRequester {
    suspend fun request(request: AmRequest): AmResponse
}

class CloudLibraryClient(
    private val store: CloudStoreRequester,
    private val guid: String,
    private val nowSeconds: () -> Long = { Clock.System.now().epochSeconds },
) {
    private val gate = Mutex()
    private var identity: CloudIdentity? = null
    private var sessionId = 0L
    private var revision = 0L

    private suspend fun post(op: String, url: String, headers: Map<String, String>, body: ByteArray): ByteArray {
        val options = currentRequestOptions().copy(
            followRedirects = false, maxRetries = 0, sign = false, includeCookies = false, redactLogs = true,
        )
        val response = store.request(AmRequest("POST", url, headers, body, options))
        return try {
            if (!response.isSuccessful || (op != "enable" && response.statusCode != 200)) {
                throw CloudProtocolException(op, "Request failed", response.statusCode)
            }
            response.readAllBytes()
        } finally {
            response.close()
        }
    }

    /** Explicit opt-in: ordinary reads do not implicitly enable a library. */
    suspend fun bootstrap(): CloudIdentity = gate.withLock {
        identity?.let { return@withLock it }
        require(guid.isNotBlank())
        val raw = post(
            "enable", "https://buy.itunes.apple.com/commerce/music/cloudLibrary/enable",
            mapOf("Content-Type" to "application/x-apple-plist"),
            PlistCodec.encodeXml(PlistValue.Dict(mapOf("guid" to PlistValue.Str(guid)))),
        )
        val doc = PlistCodec.decodeDict(raw)
        if (doc["status"] != null && doc.long("status") != 0L) {
            throw CloudProtocolException("enable", "Invalid or unsuccessful status", code = doc.long("status"))
        }
        val info = doc.dict("cloud-info")
        val cuid = info?.string("cuid").orEmpty()
        val troveId = info?.string("troveid").orEmpty()
        if (cuid.isBlank() || cuid.any { it !in '!'..'~' } || troveId.isBlank()) {
            throw CloudProtocolException("enable", "Invalid cloud identity")
        }
        CloudIdentity(cuid, troveId).also { identity = it }
    }

    private suspend fun daap(path: String, root: String, body: ByteArray): DmapFields {
        val headers = buildMap {
            put("Client-Cloud-DAAP-Version", "1.6/AMPLibraryAgent-1.7.2.36")
            put("Client-DAAP-Version", "3.13")
            put("Client-iTunes-Sharing-Version", "3.15")
            put("X-DAAP-Supported-Features", "587")
            put("X-Apple-itre", "0")
            identity?.let { put("X-Apple-Cuid", it.cuid) }
            put("Content-Type", if (root == "mebp") "application/x-dmap-tagged" else "application/x-www-form-urlencoded")
        }
        val url = "https://librarydaap.itunes.apple.com/WebObjects/MZDaap.woa/daap/$path"
        return DmapReader(path, post(path, url, headers, body)).response(root)
    }

    private suspend fun refreshLocked(): DaapSessionInfo {
        if (sessionId == 0L) {
            sessionId = daap("login", "mlog", "login-reason=1".encodeToByteArray()).u32("mlid")
            if (sessionId == 0L) throw CloudProtocolException("login", "Missing session ID")
        }
        val body = "session-id=$sessionId&revision-number=1".encodeToByteArray()
        val updated = daap("update", "mupd", body).u32("musr")
        if (updated == 0L) throw CloudProtocolException("update", "Missing revision")
        revision = maxOf(revision, updated)
        return DaapSessionInfo(sessionId, revision)
    }

    suspend fun daapSession(): DaapSessionInfo = gate.withLock { refreshLocked() }
    suspend fun listTracks(): TrackDelta = listTracksDelta(0)

    suspend fun listTracksDelta(sinceRevision: Long): TrackDelta = gate.withLock {
        require(sinceRevision in 0..UINT32_MAX)
        refreshLocked()
        val body = buildString {
            append("session-id=$sessionId&revision-number=$revision&type=music&meta=all")
            if (sinceRevision != 0L) append("&delta=$sinceRevision")
        }
        val result = daap("databases/1/items", "adbs", body.encodeToByteArray())
        val tracks = buildList { result.items("items") { add(it.track()) } }
        val deleted = buildList {
            result["mudl"]?.visit { name, payload ->
                if (name != "miid") throw CloudProtocolException("items", "Expected miid in mudl")
                add(payload.number(4))
            }
        }
        TrackDelta(tracks, deleted, revision, result.u8("muty") == 1)
    }

    suspend fun editTracks(edits: List<TrackEdit>): Long {
        val batch = edits.toList()
        return write("mebs", batch.map { it.cloudId }) {
            container("mlcl") { for (edit in batch) container("mlit") { metadata(edit) } }
        }
    }

    suspend fun deleteTracks(cloudIds: List<Long>, mode: DeleteMode): Long {
        val ids = cloudIds.toList()
        return write("mebr", ids) {
            u32("ajDM", mode.wireValue)
            container("mida") { for (id in ids) u32("miid", id) }
            u32("aeMk", 1)
        }
    }

    internal suspend fun write(command: String, ids: List<Long>, payload: DmapWriter.() -> Unit): Long {
        require(ids.isNotEmpty() && ids.all { it in 1..UINT32_MAX })
        val pending = ids.groupingBy { it }.eachCount().toMutableMap()
        val fields = DmapWriter().apply(payload)
        return gate.withLock {
            if (revision == 0L) refreshLocked()
            val prior = revision
            val header = dmap {
                u32("mstc", nowSeconds())
                u32("mlid", sessionId)
                u32("musr", prior)
                u8("mikd", 2)
            }
            val result = daap("databases/1/edit", "mebp", dmap { tag(command, header + fields.bytes()) })
            val updated = result.u32("musr")
            // Even a partially acknowledged batch may have advanced the server revision.
            revision = maxOf(prior, updated)
            result.items("edit") { item ->
                val id = item.u32("miid")
                val code = item.u32("mstt")
                if (code != 200L) throw CloudProtocolException("edit", "Rejected item $id", code = code)
                val count = pending[id] ?: throw CloudProtocolException("edit", "Unexpected acknowledgement for $id")
                if (count == 1) pending.remove(id) else pending[id] = count - 1
            }
            if (pending.isNotEmpty()) throw CloudProtocolException("edit", "Missing item acknowledgement")
            if (updated < prior) throw CloudProtocolException("edit", "Missing or stale revision")
            updated
        }
    }
}
