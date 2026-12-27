package dev.mochiplay.applemusic.account

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** Bind each encrypted payload to its original purpose and account, not just to a key. */
interface StorageCodec {
    fun seal(purpose: String, plaintext: ByteArray): ByteArray
    fun open(purpose: String, raw: ByteArray): ByteArray
}

internal const val ENVELOPE_MARKER = "\$amdl_enc"

fun isEncryptedEnvelope(raw: ByteArray): Boolean = try {
    val doc = Json.parseToJsonElement(raw.decodeToString()) as? JsonObject
    doc?.containsKey(ENVELOPE_MARKER) == true
} catch (_: IllegalArgumentException) {
    false
}
