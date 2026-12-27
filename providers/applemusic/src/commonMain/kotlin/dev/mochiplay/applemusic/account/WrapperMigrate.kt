package dev.mochiplay.applemusic.account

import dev.mochiplay.applemusic.internal.platform.AmFile

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private val androidIdPattern = Regex("[0-9a-f]{16}")
private val storefrontPattern = Regex("[0-9]{6}(?:-[0-9]+(?:,[0-9]+)*)?|[a-zA-Z]{2}")

/** Import only display and device metadata from an explicitly supplied configuration. */
fun parseWrapperConfig(config: String): DeviceProfile {
    val fields = try {
        Json.parseToJsonElement(config) as? JsonObject ?: throw ErrCredentialCorrupt()
    } catch (_: IllegalArgumentException) {
        throw ErrCredentialCorrupt()
    }
    fun field(name: String): String {
        val value = fields[name] ?: return ""
        return (value as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim() ?: throw ErrCredentialCorrupt()
    }
    return DeviceProfile(
        storefront = field("storefront"),
        platformName = field("platform_name"),
        deviceId = field("device_id"),
        androidId = field("android_id").lowercase(),
        guid = field("guid"),
        storeGuid = field("store_guid"),
        userAgent = field("user_agent"),
    ).validated()
}

/** Reads only the legacy metadata files. The caller must obtain fresh MusicKit authorization. */
fun readWrapperDir(dir: AmFile): DeviceProfile {
    val root = dir.canonicalFile
    fun read(name: String, limit: Int): String? {
        val file = AmFile(root, name)
        if (!file.exists()) return null
        if (file.canonicalFile != file || !file.isFile() || file.length() !in 1L..limit.toLong()) throw ErrCredentialCorrupt()
        return file.readText().trim()
    }
    val identity = read("identity.json", 65536)?.let(::parseWrapperConfig) ?: DeviceProfile()
    return identity.copy(
        androidId = read("ANDROID_ID", 128)?.lowercase() ?: identity.androidId,
        storefront = read("STOREFRONT_ID", 128) ?: identity.storefront,
    ).validated()
}

private fun DeviceProfile.validated(): DeviceProfile {
    if (androidId.isNotEmpty() && !androidIdPattern.matches(androidId)) throw ErrCredentialCorrupt()
    if (storefront.isNotEmpty() && !storefrontPattern.matches(storefront)) throw ErrCredentialCorrupt()
    if (androidId.isEmpty() && deviceId.isEmpty() && guid.isEmpty() && storeGuid.isEmpty() && storefront.isEmpty()) {
        throw ErrCredentialCorrupt()
    }
    return this
}
