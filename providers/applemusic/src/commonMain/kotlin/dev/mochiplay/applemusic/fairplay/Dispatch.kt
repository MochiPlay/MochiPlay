package dev.mochiplay.applemusic.fairplay

// subPlaybackDispatch XML plist helpers, port of dispatch.go.

private fun escapeXmlText(s: String): String {
    val out = StringBuilder(s.length + 8)
    for (c in s) {
        when (c) {
            '&' -> out.append("&amp;")
            '\'' -> out.append("&#39;")
            '<' -> out.append("&lt;")
            '>' -> out.append("&gt;")
            '"' -> out.append("&#34;")
            '\t' -> out.append("&#x9;")
            '\n' -> out.append("&#xA;")
            '\r' -> out.append("&#xD;")
            else -> out.append(c)
        }
    }
    return out.toString()
}

/**
 * XML plist 1.0 encoder for dispatch dictionaries, matching the Go reference
 * plist.MarshalXML output (sorted keys, tab indent, <data> base64 wrapped at 76
 * columns). Only strings and byte arrays occur in dispatch documents.
 */
private fun marshalDispatchPlist(doc: Map<String, Any?>): ByteArray {
    val sb = StringBuilder()
    sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
    sb.append("<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" \"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n")
    sb.append("<plist version=\"1.0\">\n")
    fun indent(depth: Int) { repeat(depth) { sb.append('\t') } }
    fun encode(value: Any?, depth: Int) {
        when (value) {
            is String -> {
                indent(depth)
                sb.append("<string>").append(escapeXmlText(value)).append("</string>\n")
            }
            is ByteArray -> {
                indent(depth)
                sb.append("<data>\n")
                val enc = base64StdEncode(value)
                var i = 0
                while (i < enc.length) {
                    val end = minOf(i + 76, enc.length)
                    indent(depth)
                    sb.append(enc, i, end).append('\n')
                    i = end
                }
                indent(depth)
                sb.append("</data>\n")
            }
            else -> throw IllegalArgumentException("plist: unsupported dispatch value type ${value?.let { it::class.simpleName }}")
        }
    }
    if (doc.isEmpty()) {
        sb.append("<dict/>\n")
    } else {
        sb.append("<dict>\n")
        for (k in doc.keys.sorted()) {
            sb.append("\t<key>").append(escapeXmlText(k)).append("</key>\n")
            encode(doc[k], 1)
        }
        sb.append("</dict>\n")
    }
    sb.append("</plist>\n")
    return sb.toString().encodeToByteArray()
}

private fun isExplicitNonHLSURL(raw: String): Boolean {
    val p = urlPathLower(raw) ?: return true
    val exts = listOf(".m4p", ".m4a", ".mp4", ".m4v", ".mov", ".aac", ".mp3", ".flac", ".alac", ".wav")
    for (ext in exts) if (p.endsWith(ext)) return true
    return false
}

private fun isHLSPlaylistURL(raw: String): Boolean {
    val p = urlPathLower(raw) ?: return false
    return p.endsWith(".m3u8") || p.endsWith(".m3u")
}

/** Extracts the lower-cased path component of a URL, or null when Go's url.Parse would fail. */
private fun urlPathLower(raw: String): String? {
    val s = raw.trim()
    for (c in s) if (c.code < 0x20 || c.code == 0x7f) return null
    var end = s.length
    val q = s.indexOfAny(charArrayOf('?', '#'))
    if (q >= 0) end = q
    val before = s.substring(0, end)
    val schemeIdx = before.indexOf("://")
    val path: String = if (schemeIdx >= 0) {
        val afterScheme = before.substring(schemeIdx + 3)
        val slash = afterScheme.indexOf('/')
        if (slash >= 0) afterScheme.substring(slash) else ""
    } else {
        val colon = before.indexOf(':')
        val slash = before.indexOf('/')
        if (colon >= 0 && (slash < 0 || colon < slash) &&
            before.substring(0, colon).all { it.isLetterOrDigit() || it == '+' || it == '-' || it == '.' }
        ) {
            ""
        } else {
            before
        }
    }
    return path.lowercase()
}

/** Builds the XML plist body for subPlaybackDispatch. */
fun BuildDispatchBody(guid: String, adamID: String, sbsyncPkt: ByteArray, kbsyncPkt: ByteArray): ByteArray {
    val doc = LinkedHashMap<String, Any?>()
    doc["guid"] = guid
    doc["salableAdamId"] = adamID
    doc["productType"] = "S"
    doc["pricingParameters"] = "SUBS"
    doc["price"] = "0"
    if (kbsyncPkt.isNotEmpty()) doc["kbsync"] = kbsyncPkt
    if (sbsyncPkt.isNotEmpty()) doc["sbsync"] = base64StdEncode(sbsyncPkt)
    return marshalDispatchPlist(doc)
}

@Suppress("UNCHECKED_CAST")
private fun asMap(v: Any?): Map<String, Any?>? = v as? Map<String, Any?>

private fun firstSongItem(doc: Map<String, Any?>?): Map<String, Any?>? {
    if (doc == null) return null
    val list = doc["songList"] as? List<*> ?: return null
    if (list.isEmpty()) return null
    return asMap(list[0])
}

/**
 * Extracts the master HLS playlist URL from a decoded subPlaybackDispatch plist dictionary.
 * Throws [FairPlayError] with kind [FairPlayErrorKind.NO_HLS_PLAYLIST] when only legacy
 * non-HLS assets are present.
 */
fun DispatchPlaylistURL(doc: Map<String, Any?>?): String {
    val item = firstSongItem(doc) ?: fail("subPlaybackDispatch returned no items")
    var hasNonHLSAsset = false
    for (key in listOf("mp-hls-playlist-url", "hls-playlist-url")) {
        val raw = item[key]
        if (raw is String) {
            val s = raw.trim()
            if (s.isEmpty()) continue
            if (isExplicitNonHLSURL(s)) {
                hasNonHLSAsset = true
                continue
            }
            return s
        }
    }
    val assets = item["assets"] as? List<*>
    if (assets != null) {
        for (a in assets) {
            val m = asMap(a) ?: continue
            val raw = m["URL"]
            if (raw is String) {
                val u = raw.trim()
                if (u.isEmpty()) continue
                if (isHLSPlaylistURL(u)) return u
                hasNonHLSAsset = true
            }
        }
    }
    if (hasNonHLSAsset) {
        throw FairPlayError(FairPlayErrorKind.NO_HLS_PLAYLIST, "subPlaybackDispatch returned no HLS playlist URL")
    }
    fail("subPlaybackDispatch returned no playlist URL")
}

/**
 * Extracts an optional inline base64 CKC blob from a decoded subPlaybackDispatch
 * plist dictionary. Returns null when absent/empty; throws on invalid base64.
 */
fun DispatchCKC(doc: Map<String, Any?>?): ByteArray? {
    val item = firstSongItem(doc) ?: return null
    val enc = item["ckc"] as? String
    if (enc == null || enc.isEmpty()) return null
    return base64StdDecode(enc)
}

/** Structured server refusal fields and recovery guidance extracted from a failed subPlaybackDispatch response. */
data class DispatchDiagnostics(
    val FailureType: String,
    val ErrorCode: String,
    val Status: String,
    val MAllowed: Boolean?,
    val CustomerMessage: String,
    val DialogMessage: String,
    val Hint: String,
)

private val dispatchServiceHints: Map<String, String> = mapOf(
    "AMD-Action:subPlaybackDispatch:SM" to "AMD device/OTP verification rejected on subPlaybackDispatch — check system clock synchronization (or stale CDN clock skew), verify the store profile, or re-authenticate.",
    "5113" to "FairPlay subscription keybag/sbsync refresh refused — verify the store profile User-Agent carries (dt:66) and that the account has an active subscription, then re-authenticate.",
    "3076" to "Track is currently unavailable for this account or storefront — verify storefront availability for this track.",
    "3077" to "Playback asset unavailable for this account or storefront — verify storefront availability for this track.",
    "3046" to "Item playback not permitted in the current storefront or region — verify that your account storefront matches the track region.",
    "3006" to "Account authorization refused for playback — refresh account credentials and verify subscription eligibility.",
)

private fun cleanDocStr(v: Any?): String = when (v) {
    null -> ""
    is Boolean -> ""
    is String -> v.trim()
    else -> v.toString().trim()
}

private fun extractDialogMessage(doc: Map<String, Any?>?): String {
    val dialog = asMap(doc?.get("dialog")) ?: return ""
    val parts = ArrayList<String>()
    for (key in listOf("message", "explanation")) {
        val value = cleanDocStr(dialog[key])
        if (value.isEmpty()) continue
        if (parts.none { it == value }) parts.add(value)
    }
    return parts.joinToString(" — ")
}

private fun lookupDispatchHint(vararg candidates: String): String {
    for (c in candidates) {
        if (c.isEmpty()) continue
        dispatchServiceHints[c]?.let { return it }
    }
    return ""
}

/**
 * Reports whether doc is a transient AMD-Action:subPlaybackDispatch* refusal
 * (m-allowed=false, no songList, empty failureType) that typically recovers on retry.
 */
fun IsAMDClockRetryable(doc: Map<String, Any?>?): Boolean {
    if (doc == null) return false
    if (firstSongItem(doc) != null) return false
    val raw = doc["m-allowed"]
    if (raw !is Boolean || raw) return false
    if (cleanDocStr(doc["failureType"]).isNotEmpty()) return false
    return cleanDocStr(doc["customerMessage"]).startsWith("AMD-Action:subPlaybackDispatch")
}

/** Extracts structured server refusal fields and recovery hints from a subPlaybackDispatch response dictionary. */
fun DiagnoseDispatchDocument(doc: Map<String, Any?>?): DispatchDiagnostics? {
    if (doc == null) return null
    val failureType = cleanDocStr(doc["failureType"])
    val errorCode = cleanDocStr(doc["errorCode"])
    val statusStr = cleanDocStr(doc["status"])
    val hasNonZeroErr = errorCode.isNotEmpty() && errorCode != "0"
    val hasNonZeroStatus = statusStr.isNotEmpty() && statusStr != "0"
    val rawAllowed = doc["m-allowed"]
    val hasAllowed = rawAllowed is Boolean
    val mAllowedFalse = hasAllowed && rawAllowed == false
    val customerMsg = cleanDocStr(doc["customerMessage"])
    val dialogMsg = extractDialogMessage(doc)
    val hint = lookupDispatchHint(errorCode, failureType, statusStr, customerMsg)

    if (failureType.isEmpty() && !hasNonZeroErr && !hasNonZeroStatus && !mAllowedFalse &&
        customerMsg.isEmpty() && dialogMsg.isEmpty() && hint.isEmpty()
    ) {
        return null
    }
    return DispatchDiagnostics(
        FailureType = failureType,
        ErrorCode = if (hasNonZeroErr) errorCode else "",
        Status = if (hasNonZeroStatus) statusStr else "",
        MAllowed = if (mAllowedFalse) false else null,
        CustomerMessage = customerMsg,
        DialogMessage = dialogMsg,
        Hint = hint,
    )
}

/** Formats a clear user-facing error message for a failed subPlaybackDispatch response dictionary. */
fun FormatDispatchFailure(doc: Map<String, Any?>?, defaultMsg0: String = ""): String {
    val defaultMsg = if (defaultMsg0.isEmpty()) "subPlaybackDispatch returned no playlist URL" else defaultMsg0
    val diag = DiagnoseDispatchDocument(doc) ?: return defaultMsg
    val parts = ArrayList<String>()
    if (diag.FailureType.isNotEmpty()) parts.add("failureType=" + diag.FailureType)
    if (diag.ErrorCode.isNotEmpty()) parts.add("errorCode=" + diag.ErrorCode)
    if (diag.Status.isNotEmpty()) parts.add("status=" + diag.Status)
    if (diag.MAllowed == false) parts.add("m-allowed=false")
    if (diag.CustomerMessage.isNotEmpty()) parts.add("customerMessage=" + diag.CustomerMessage)
    if (diag.DialogMessage.isNotEmpty()) parts.add("dialog=" + diag.DialogMessage)
    var base = defaultMsg
    if (parts.isNotEmpty()) base = "subPlaybackDispatch rejected (${parts.joinToString(", ")})"
    if (diag.Hint.isNotEmpty()) return base + " — " + diag.Hint
    return base
}

/** Extracts and base64-decodes the subscription key bag from a decoded subPlaybackDispatch dictionary. */
fun DispatchSubKeyBag(doc: Map<String, Any?>?): ByteArray? {
    if (doc == null) return null
    val sources = ArrayList<Map<String, Any?>>()
    sources.add(doc)
    val list = doc["songList"] as? List<*>
    if (list != null && list.isNotEmpty()) {
        asMap(list[0])?.let { sources.add(it) }
    }
    for (src in sources) {
        for (key in listOf("subKeyBag", "sub-key-bag", "subscription-key-bag")) {
            when (val v = src[key]) {
                is ByteArray -> if (v.isNotEmpty()) return v.copyOf()
                is String -> {
                    val s = v.trim()
                    if (s.isEmpty()) continue
                    val dec = try {
                        base64StdDecode(s)
                    } catch (_: Exception) {
                        null
                    }
                    if (dec != null && dec.isNotEmpty()) return dec
                    val raw = try {
                        base64RawDecode(s)
                    } catch (_: Exception) {
                        null
                    }
                    if (raw != null && raw.isNotEmpty()) return raw
                }
            }
        }
    }
    return null
}
