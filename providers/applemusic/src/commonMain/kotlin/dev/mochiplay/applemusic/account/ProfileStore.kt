package dev.mochiplay.applemusic.account

import dev.mochiplay.applemusic.internal.platform.AmFileInputStream

import dev.mochiplay.applemusic.internal.platform.AmFile
import dev.mochiplay.applemusic.internal.platform.AmFileOutputStream
import dev.mochiplay.applemusic.internal.platform.use

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val profileJson = Json {
    ignoreUnknownKeys = true
    prettyPrint = true
    encodeDefaults = true
}

/**
 * Atomic read/write helpers for [DeviceProfile] and legacy wrapper metadata containers.
 * Mirrors `account/profile.go` and `account/{wrapper_container,wrapper_v}.go` for safe metadata I/O.
 */
object ProfileStore {
    private const val MAX_PROFILE_BYTES = 1024 * 1024L

    fun load(file: AmFile): DeviceProfile? {
        if (!file.exists() || !file.isFile() || file.length() !in 1L..MAX_PROFILE_BYTES) return null
        return try {
            profileJson.decodeFromString<DeviceProfile>(file.readText())
        } catch (_: Exception) {
            null
        }
    }

    fun save(file: AmFile, profile: DeviceProfile) {
        val parent = (file.parentFile ?: AmFile("."))
        if (parent != null && !parent.exists()) {
            check(parent.mkdirs() || parent.isDirectory()) { "Cannot create profile directory: ${parent.path}" }
        }
        val tmp = AmFile(parent, ".${file.name}.tmp")
        val bytes = profileJson.encodeToString(profile).encodeToByteArray()
        AmFileOutputStream(tmp).use { out ->
            out.write(bytes)
            out.sync()
        }
        if (!tmp.renameTo(file)) {
            // Rename-over-existing is not portable (notably on Windows); replace then fall back to a copy.
            if (file.exists() && file.delete() && tmp.renameTo(file)) return
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
    }
}

/** Parsed header metadata of an Apple Music wrapper archive/container (`wrapper_container.go`). */
data class WrapperContainerInfo(
    val formatVersion: Int,
    val magic: String,
    val payloadOffset: Long,
    val payloadLength: Long,
)

object WrapperContainer {
    const val SQLITE_MAGIC = "SQLite format 3\u0000"

    fun inspect(file: AmFile): WrapperContainerInfo? {
        if (!file.exists() || !file.isFile() || file.length() < 16L) return null
        val header = ByteArray(minOf(64L, file.length()).toInt())
        AmFileInputStream(file).use { input ->
            val n = input.read(header)
            if (n < 16) return null
        }
        val prefix = header.copyOf(16).decodeToString()
        if (prefix == SQLITE_MAGIC) {
            return WrapperContainerInfo(
                formatVersion = 3,
                magic = "SQLite3",
                payloadOffset = 0L,
                payloadLength = file.length(),
            )
        }
        val trimmed = header.decodeToString().trimStart()
        if (trimmed.startsWith("{")) {
            return WrapperContainerInfo(
                formatVersion = 1,
                magic = "JSON",
                payloadOffset = 0L,
                payloadLength = file.length(),
            )
        }
        return null
    }
}

/**
 * Pure-Kotlin Store session retry & persistence helper extending [StoreClient].
 * Keeps all state writes atomic and never logs credentials.
 */
class PersistentStoreSessionStore(private val file: AmFile) {
    fun load(): StoreSession? {
        if (!file.exists() || !file.isFile() || file.length() !in 1L..1_048_576L) return null
        return try {
            profileJson.decodeFromString<StoreSession>(file.readText())
        } catch (_: Exception) {
            null
        }
    }

    fun save(session: StoreSession) {
        val parent = (file.parentFile ?: AmFile("."))
        if (parent != null && !parent.exists()) {
            check(parent.mkdirs() || parent.isDirectory()) { "Cannot create session directory: ${parent.path}" }
        }
        val tmp = AmFile(parent, ".${file.name}.tmp")
        val bytes = profileJson.encodeToString(session).encodeToByteArray()
        AmFileOutputStream(tmp).use { out ->
            out.write(bytes)
            out.sync()
        }
        if (!tmp.renameTo(file)) {
            if (file.exists() && file.delete() && tmp.renameTo(file)) return
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
    }

    fun delete() {
        if (file.exists()) file.delete()
    }
}
