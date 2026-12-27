package dev.mochiplay.applemusic.account

import java.io.File
import java.io.FileOutputStream
import kotlinx.serialization.json.Json

/**
 * Port of `account/codec.go`: codec-aware credential payload helpers and atomic session/profile
 * persistence. A null codec keeps legacy plaintext storage while refusing to read or overwrite an
 * existing encrypted `$amdl_enc` envelope, so a missing key can never destroy a locked record.
 */
object CredentialCodec {
    const val PURPOSE_SESSION: String = "amcore:session"
    const val PURPOSE_DEVICE: String = "amcore:device"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val sessionWriteLock = Any()
    private val profileWriteLock = Any()

    /** Serializes multi-file session commits and removals against concurrent token persistence. */
    fun <T> withSessionWriteLock(fn: () -> T): T = synchronized(sessionWriteLock) { fn() }

    fun openCredentialPayload(purpose: String, raw: ByteArray, codec: StorageCodec?): ByteArray {
        if (codec == null) {
            if (isEncryptedEnvelope(raw)) throw ErrCredentialLocked()
            return raw
        }
        return codec.open(purpose, raw)
    }

    fun sealCredentialPayload(purpose: String, plaintext: ByteArray, codec: StorageCodec?): ByteArray =
        if (codec == null) plaintext.copyOf() else codec.seal(purpose, plaintext)

    /** Refuses a plaintext overwrite when [path] currently holds an encrypted credential envelope. */
    fun checkNilCodecOverwrite(path: File) {
        if (!path.exists()) return
        if (!path.isFile) throw ErrCredentialCorrupt()
        if (isEncryptedEnvelope(path.readBytes())) throw ErrCredentialLocked()
    }

    private fun writeAtomic(path: File, data: ByteArray) {
        val parent = path.absoluteFile.parentFile
        if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.isDirectory) {
            throw java.io.IOException("Cannot create credential directory")
        }
        val tmp = File.createTempFile(".amcred-", ".tmp", parent)
        try {
            FileOutputStream(tmp).use { out ->
                out.write(data)
                out.fd.sync()
            }
            try {
                tmp.setReadable(false, false)
                tmp.setReadable(true, true)
                tmp.setWritable(false, false)
                tmp.setWritable(true, true)
                tmp.setExecutable(false, false)
            } catch (_: SecurityException) {
                // Permissions are best-effort on file systems that do not model POSIX modes.
            }
            if (path.exists()) {
                val backup = File(parent, ".${path.name}.bak-${System.nanoTime()}")
                if (!path.renameTo(backup)) {
                    if (!path.delete() || !tmp.renameTo(path)) throw java.io.IOException("Could not replace credential file")
                    backup.delete()
                    return
                }
                if (!tmp.renameTo(path)) {
                    backup.renameTo(path)
                    throw java.io.IOException("Could not commit credential file")
                }
                backup.delete()
            } else if (!tmp.renameTo(path)) {
                throw java.io.IOException("Could not commit credential file")
            }
        } finally {
            tmp.delete()
        }
    }

    /** Loads a device profile JSON with codec semantics. Missing files return null. */
    fun loadProfileWithCodec(path: File, codec: StorageCodec?): DeviceProfile? {
        if (!path.exists()) return null
        val plain = try {
            openCredentialPayload(PURPOSE_DEVICE, path.readBytes(), codec)
        } catch (e: ErrCredentialLocked) {
            throw e
        } catch (e: ErrCredentialCorrupt) {
            throw e
        } catch (_: Exception) {
            throw ErrCredentialCorrupt()
        }
        return try {
            json.decodeFromString(DeviceProfile.serializer(), plain.decodeToString())
        } catch (_: Exception) {
            throw ErrCredentialCorrupt()
        } finally {
            plain.fill(0)
        }
    }

    /** Atomically saves a device profile using [PURPOSE_DEVICE] for sealing. */
    fun saveProfileWithCodec(path: File, profile: DeviceProfile, codec: StorageCodec?) {
        val raw = json.encodeToString(DeviceProfile.serializer(), profile).encodeToByteArray()
        val out = try {
            sealCredentialPayload(PURPOSE_DEVICE, raw, codec)
        } finally {
            raw.fill(0)
        }
        synchronized(profileWriteLock) {
            if (codec == null) checkNilCodecOverwrite(path)
            writeAtomic(path, out)
        }
    }

    /** Loads a flat session JSON with codec semantics. Missing files return null. */
    fun loadStoreSessionWithCodec(path: File, codec: StorageCodec?): StoreSession? {
        if (!path.exists()) return null
        val plain = try {
            openCredentialPayload(PURPOSE_SESSION, path.readBytes(), codec)
        } catch (e: ErrCredentialLocked) {
            throw e
        } catch (e: ErrCredentialCorrupt) {
            throw e
        } catch (_: Exception) {
            throw ErrCredentialCorrupt()
        }
        return try {
            json.decodeFromString(StoreSession.serializer(), plain.decodeToString())
        } catch (_: Exception) {
            throw ErrCredentialCorrupt()
        } finally {
            plain.fill(0)
        }
    }

    /** Atomically saves a run session using [PURPOSE_SESSION] for sealing. */
    fun saveRunSessionWithCodec(path: File, session: StoreSession, codec: StorageCodec?) {
        val raw = json.encodeToString(StoreSession.serializer(), session).encodeToByteArray()
        val out = try {
            sealCredentialPayload(PURPOSE_SESSION, raw, codec)
        } finally {
            raw.fill(0)
        }
        synchronized(sessionWriteLock) {
            if (codec == null) checkNilCodecOverwrite(path)
            writeAtomic(path, out)
        }
    }

    /**
     * Atomically caches replacement AMP tokens in an existing session JSON, preserving all other
     * fields. A rejected empty token set clears the stored tokens. Returns false when the file or
     * targeted session does not exist; a locked/corrupt file still throws.
     */
    fun updateSessionAmpTokensWithCodec(
        path: File,
        tokens: AMPTokens,
        codec: StorageCodec?,
        targetAccountId: String? = null,
    ): Boolean = synchronized(sessionWriteLock) {
        if (!path.exists()) return@synchronized false
        val current = loadStoreSessionWithCodec(path, codec) ?: return@synchronized false
        if (targetAccountId != null && current.accountId != targetAccountId) return@synchronized false
        val updated = current.copy(tokens = tokens.takeUnless { it.apiToken.isBlank() && it.mediaUserToken.isBlank() && it.apiTokenExpiresAt == 0.0 })
        val raw = json.encodeToString(StoreSession.serializer(), updated).encodeToByteArray()
        val out = try {
            sealCredentialPayload(PURPOSE_SESSION, raw, codec)
        } finally {
            raw.fill(0)
        }
        if (codec == null) checkNilCodecOverwrite(path)
        writeAtomic(path, out)
        true
    }
}

// PascalCase aliases matching the exported Go names.
fun WithSessionWriteLock(fn: () -> Unit) = CredentialCodec.withSessionWriteLock(fn)
fun OpenCredentialPayload(purpose: String, raw: ByteArray, codec: StorageCodec?): ByteArray =
    CredentialCodec.openCredentialPayload(purpose, raw, codec)
fun SealCredentialPayload(purpose: String, plaintext: ByteArray, codec: StorageCodec?): ByteArray =
    CredentialCodec.sealCredentialPayload(purpose, plaintext, codec)
fun CheckNilCodecOverwrite(path: File) = CredentialCodec.checkNilCodecOverwrite(path)
fun LoadProfileWithCodec(path: File, codec: StorageCodec?): DeviceProfile? =
    CredentialCodec.loadProfileWithCodec(path, codec)
fun LoadProfileWithCodec(path: String, codec: StorageCodec?): DeviceProfile? =
    CredentialCodec.loadProfileWithCodec(File(path), codec)
fun SaveProfileWithCodec(path: File, profile: DeviceProfile, codec: StorageCodec?) =
    CredentialCodec.saveProfileWithCodec(path, profile, codec)
fun SaveProfileWithCodec(path: String, profile: DeviceProfile, codec: StorageCodec?) =
    CredentialCodec.saveProfileWithCodec(File(path), profile, codec)
fun LoadStoreSessionWithCodec(path: File, codec: StorageCodec?): StoreSession? =
    CredentialCodec.loadStoreSessionWithCodec(path, codec)
fun LoadStoreSessionWithCodec(path: String, codec: StorageCodec?): StoreSession? =
    CredentialCodec.loadStoreSessionWithCodec(File(path), codec)
fun SaveRunSessionWithCodec(path: File, session: StoreSession, codec: StorageCodec?) =
    CredentialCodec.saveRunSessionWithCodec(path, session, codec)
fun SaveRunSessionWithCodec(path: String, session: StoreSession, codec: StorageCodec?) =
    CredentialCodec.saveRunSessionWithCodec(File(path), session, codec)
fun UpdateSessionAMPTokensWithCodec(path: File, tokens: AMPTokens, codec: StorageCodec?): Boolean =
    CredentialCodec.updateSessionAmpTokensWithCodec(path, tokens, codec)
fun UpdateSessionAMPTokensWithCodec(path: String, tokens: AMPTokens, codec: StorageCodec?): Boolean =
    CredentialCodec.updateSessionAmpTokensWithCodec(File(path), tokens, codec)
