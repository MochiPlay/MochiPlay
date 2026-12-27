package dev.mochiplay.applemusic.account

import dev.mochiplay.applemusic.internal.crypto.AmEncoding
import java.util.Locale

/** sbsync sync-type values (Go `fairplay.SyncTypeTrack` / `fairplay.SyncTypeLease`). */
const val WINDOWS_SYNC_TYPE_TRACK: UInt = 302u
const val WINDOWS_SYNC_TYPE_LEASE: UInt = 308u

/** Raised when a subPlaybackDispatch document carries no usable playlist URL. */
class WindowsDispatchException(message: String) : Exception(message)

/** Go `fairplay.DispatchDiagnostics`. */
data class DispatchDiagnostics(
    val failureType: String = "",
    val errorCode: String = "",
    val status: String = "",
    val mAllowed: Boolean? = null,
    val customerMessage: String = "",
    val dialogMessage: String = "",
    val hint: String = "",
)

private val DISPATCH_NO_HLS_PLAYLIST = "subPlaybackDispatch returned no HLS playlist URL"
private val NON_HLS_EXTENSIONS = listOf(".m4p", ".m4a", ".mp4", ".m4v", ".mov", ".aac", ".mp3", ".flac", ".alac", ".wav")

private val dispatchServiceHints: Map<String, String> = mapOf(
    "AMD-Action:subPlaybackDispatch:SM" to "AMD device/OTP verification rejected on subPlaybackDispatch — check system clock synchronization (or stale CDN clock skew), verify the store profile, or re-authenticate.",
    "5113" to "FairPlay subscription keybag/sbsync refresh refused — verify the store profile User-Agent carries (dt:66) and that the account has an active subscription, then re-authenticate.",
    "3076" to "Track is currently unavailable for this account or storefront — verify storefront availability for this track.",
    "3077" to "Playback asset unavailable for this account or storefront — verify storefront availability for this track.",
    "3046" to "Item playback not permitted in the current storefront or region — verify that your account storefront matches the track region.",
    "3006" to "Account authorization refused for playback — refresh account credentials and verify subscription eligibility.",
)

private fun windowsFirstSongItem(doc: Map<String, Any?>?): Map<*, *>? {
    if (doc == null) return null
    val list = doc["songList"] as? List<*> ?: return null
    if (list.isEmpty()) return null
    return list[0] as? Map<*, *>
}

private fun isExplicitNonHlsUrl(raw: String): Boolean {
    val path = (WindowsSupport.urlPathOf(raw) ?: return true).lowercase(Locale.ROOT)
    return NON_HLS_EXTENSIONS.any { path.endsWith(it) }
}

private fun isHlsPlaylistUrl(raw: String): Boolean {
    val path = (WindowsSupport.urlPathOf(raw) ?: return false).lowercase(Locale.ROOT)
    return path.endsWith(".m3u8") || path.endsWith(".m3u")
}

/** Go `fairplay.DispatchPlaylistURL`: extracts the master HLS playlist URL or throws [WindowsDispatchException]. */
fun windowsDispatchPlaylistURL(doc: Map<String, Any?>?): String {
    val item = windowsFirstSongItem(doc) ?: throw WindowsDispatchException("subPlaybackDispatch returned no items")
    var hasNonHlsAsset = false
    for (key in listOf("mp-hls-playlist-url", "hls-playlist-url")) {
        val s = (item[key] as? String)?.trim() ?: continue
        if (s.isEmpty()) continue
        if (isExplicitNonHlsUrl(s)) { hasNonHlsAsset = true; continue }
        return s
    }
    val assets = item["assets"] as? List<*>
    if (assets != null) {
        for (asset in assets) {
            val m = asset as? Map<*, *> ?: continue
            val u = (m["URL"] as? String)?.trim() ?: continue
            if (u.isEmpty()) continue
            if (isHlsPlaylistUrl(u)) return u
            hasNonHlsAsset = true
        }
    }
    if (hasNonHlsAsset) throw WindowsDispatchException(DISPATCH_NO_HLS_PLAYLIST)
    throw WindowsDispatchException("subPlaybackDispatch returned no playlist URL")
}

/** Go `fairplay.DispatchSubKeyBag`: base64-decodes the subscription key bag when present. */
fun windowsDispatchSubKeyBag(doc: Map<String, Any?>?): ByteArray? {
    if (doc == null) return null
    val sources = ArrayList<Map<*, *>>()
    sources.add(doc)
    windowsFirstSongItem(doc)?.let { sources.add(it) }
    for (src in sources) {
        for (key in listOf("subKeyBag", "sub-key-bag", "subscription-key-bag")) {
            when (val v = src[key]) {
                is ByteArray -> if (v.isNotEmpty()) return v.copyOf()
                is String -> {
                    val s = v.trim()
                    if (s.isEmpty()) continue
                    decodeStdBase64(s)?.takeIf { it.isNotEmpty() }?.let { return it }
                }
            }
        }
    }
    return null
}

internal fun decodeStdBase64(value: String): ByteArray? {
    val clean = value.filterNot { it.isWhitespace() }
    if (clean.length % 4 == 1) return null
    val padded = clean + "=".repeat((4 - clean.length.mod(4)).mod(4))
    return try { AmEncoding.base64Decode(padded) } catch (_: IllegalArgumentException) { null }
}

private fun cleanDocStr(v: Any?): String {
    if (v == null) return ""
    if (v is Boolean) return ""
    val text = when (v) {
        is String -> v
        is Double -> if (v.isFinite() && v == kotlin.math.truncate(v) &&
            v >= Long.MIN_VALUE.toDouble() && v <= Long.MAX_VALUE.toDouble()) v.toLong().toString() else v.toString()
        is Float -> cleanDocStr(v.toDouble())
        is ULong -> v.toString()
        else -> v.toString()
    }
    return text.trim()
}

private fun extractDialogMessage(doc: Map<String, Any?>): String {
    val dialog = doc["dialog"] as? Map<*, *> ?: return ""
    val parts = ArrayList<String>()
    for (key in listOf("message", "explanation")) {
        val value = cleanDocStr(dialog[key])
        if (value.isEmpty()) continue
        if (parts.none { it == value }) parts.add(value)
    }
    return parts.joinToString(" — ")
}

private fun lookupDispatchHint(candidates: List<String>): String {
    for (c in candidates) {
        if (c.isEmpty()) continue
        dispatchServiceHints[c]?.let { return it }
    }
    return ""
}

/** Go `fairplay.IsAMDClockRetryable`. */
fun windowsIsAMDClockRetryable(doc: Map<String, Any?>?): Boolean {
    if (doc == null) return false
    if (windowsFirstSongItem(doc) != null) return false
    val mAllowed = doc["m-allowed"] as? Boolean ?: return false
    if (mAllowed) return false
    if (cleanDocStr(doc["failureType"]).isNotEmpty()) return false
    return cleanDocStr(doc["customerMessage"]).startsWith("AMD-Action:subPlaybackDispatch")
}

/** Go `fairplay.DiagnoseDispatchDocument`. */
fun windowsDiagnoseDispatchDocument(doc: Map<String, Any?>?): DispatchDiagnostics? {
    if (doc == null) return null
    val failureType = cleanDocStr(doc["failureType"])
    val errorCode = cleanDocStr(doc["errorCode"])
    val statusStr = cleanDocStr(doc["status"])
    val hasNonZeroErr = errorCode.isNotEmpty() && errorCode != "0"
    val hasNonZeroStatus = statusStr.isNotEmpty() && statusStr != "0"
    val mAllowed = doc["m-allowed"] as? Boolean
    val mAllowedFalse = mAllowed == false
    val customerMsg = cleanDocStr(doc["customerMessage"])
    val dialogMsg = extractDialogMessage(doc)
    val hint = lookupDispatchHint(listOf(errorCode, failureType, statusStr, customerMsg))
    if (failureType.isEmpty() && !hasNonZeroErr && !hasNonZeroStatus && !mAllowedFalse && customerMsg.isEmpty() && dialogMsg.isEmpty() && hint.isEmpty()) {
        return null
    }
    return DispatchDiagnostics(
        failureType = failureType,
        errorCode = if (hasNonZeroErr) errorCode else "",
        status = if (hasNonZeroStatus) statusStr else "",
        mAllowed = if (mAllowedFalse) false else null,
        customerMessage = customerMsg,
        dialogMessage = dialogMsg,
        hint = hint,
    )
}

/** Go `fairplay.FormatDispatchFailure`. */
fun windowsFormatDispatchFailure(doc: Map<String, Any?>?, defaultMsg: String = ""): String {
    val fallback = defaultMsg.ifEmpty { "subPlaybackDispatch returned no playlist URL" }
    val diag = windowsDiagnoseDispatchDocument(doc) ?: return fallback
    val parts = ArrayList<String>()
    if (diag.failureType.isNotEmpty()) parts.add("failureType=" + diag.failureType)
    if (diag.errorCode.isNotEmpty()) parts.add("errorCode=" + diag.errorCode)
    if (diag.status.isNotEmpty()) parts.add("status=" + diag.status)
    if (diag.mAllowed == false) parts.add("m-allowed=false")
    if (diag.customerMessage.isNotEmpty()) parts.add("customerMessage=" + diag.customerMessage)
    if (diag.dialogMessage.isNotEmpty()) parts.add("dialog=" + diag.dialogMessage)
    val base = if (parts.isNotEmpty()) "subPlaybackDispatch rejected (${parts.joinToString(", ")})" else fallback
    return if (diag.hint.isNotEmpty()) "$base — ${diag.hint}" else base
}

/** Go `fairplay.BuildDispatchBody`: XML plist payload for the generic (track) dispatch request. */
fun buildFairPlayDispatchBody(guid: String, adamID: String, sbsyncPkt: ByteArray?, kbsyncPkt: ByteArray?): ByteArray {
    val doc = LinkedHashMap<String, Any?>()
    doc["guid"] = guid
    doc["salableAdamId"] = adamID
    doc["productType"] = "S"
    doc["pricingParameters"] = "SUBS"
    doc["price"] = "0"
    if (kbsyncPkt != null && kbsyncPkt.isNotEmpty()) doc["kbsync"] = kbsyncPkt
    if (sbsyncPkt != null && sbsyncPkt.isNotEmpty()) doc["sbsync"] = AccountAesUtil.encodeBase64(sbsyncPkt)
    return WindowsSupport.encodePlistXml(doc)
}
