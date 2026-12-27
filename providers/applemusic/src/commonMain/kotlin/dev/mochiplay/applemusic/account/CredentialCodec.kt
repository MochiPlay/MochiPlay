package dev.mochiplay.applemusic.account

import dev.mochiplay.applemusic.internal.platform.amNanoTime
import dev.mochiplay.applemusic.internal.platform.AmLock
import dev.mochiplay.applemusic.internal.platform.amSynchronized
import dev.mochiplay.applemusic.internal.platform.AmFile
import dev.mochiplay.applemusic.internal.platform.AmFileOutputStream
import dev.mochiplay.applemusic.internal.platform.use
import dev.mochiplay.applemusic.internal.platform.AmIOException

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
    private val sessionWriteLock = AmLock()
    private val profileWriteLock = AmLock()

    /** Serializes multi-file session commits and removals against concurrent token persistence. */
    fun <T> withSessionWriteLock(fn: () -> T): T = amSynchronized(sessionWriteLock) { fn() }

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
    fun checkNilCodecOverwrite(path: AmFile) {
        if (!path.exists()) return
        if (!path.isFile()) throw ErrCredentialCorrupt()
        if (isEncryptedEnvelope(path.readBytes())) throw ErrCredentialLocked()
    }

    private fun writeAtomic(path: AmFile, data: ByteArray) {
        val parent = path.absoluteFile.parentFile ?: AmFile(".")
        if (!parent.exists() && !parent.mkdirs() && !parent.isDirectory()) {
            throw AmIOException("Cannot create credential directory")
        }
        val tmp = AmFile.createTempFile(".amcred-", ".tmp", parent)
        try {
            AmFileOutputStream(tmp).use { out ->
                out.write(data)
                out.sync()
            }
            if (path.exists()) {
                val backup = AmFile(parent, ".${path.name}.bak-${amNanoTime()}")
                if (!path.renameTo(backup)) {
                    if (!path.delete() || !tmp.renameTo(path)) throw AmIOException("Could not replace credential file")
                    backup.delete()
                    return
                }
                if (!tmp.renameTo(path)) {
                    backup.renameTo(path)
                    throw AmIOException("Could not commit credential file")
                }
                backup.delete()
            } else if (!tmp.renameTo(path)) {
                throw AmIOException("Could not commit credential file")
            }
        } finally {
            tmp.delete()
        }
    }

    /** Loads a device profile JSON with codec semantics. Missing files return null. */
    fun loadProfileWithCodec(path: AmFile, codec: StorageCodec?): DeviceProfile? {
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
    fun saveProfileWithCodec(path: AmFile, profile: DeviceProfile, codec: StorageCodec?) {
        val raw = json.encodeToString(DeviceProfile.serializer(), profile).encodeToByteArray()
        val out = try {
            sealCredentialPayload(PURPOSE_DEVICE, raw, codec)
        } finally {
            raw.fill(0)
        }
        amSynchronized(profileWriteLock) {
            if (codec == null) checkNilCodecOverwrite(path)
            writeAtomic(path, out)
        }
    }

    /** Loads a flat session JSON with codec semantics. Missing files return null. */
    fun loadStoreSessionWithCodec(path: AmFile, codec: StorageCodec?): StoreSession? {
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
    fun saveRunSessionWithCodec(path: AmFile, session: StoreSession, codec: StorageCodec?) {
        val raw = json.encodeToString(StoreSession.serializer(), session).encodeToByteArray()
        val out = try {
            sealCredentialPayload(PURPOSE_SESSION, raw, codec)
        } finally {
            raw.fill(0)
        }
        amSynchronized(sessionWriteLock) {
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
        path: AmFile,
        tokens: AMPTokens,
        codec: StorageCodec?,
        targetAccountId: String? = null,
    ): Boolean = amSynchronized(sessionWriteLock) {
        if (!path.exists()) return@amSynchronized false
        val current = loadStoreSessionWithCodec(path, codec) ?: return@amSynchronized false
        if (targetAccountId != null && current.accountId != targetAccountId) return@amSynchronized false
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
fun CheckNilCodecOverwrite(path: AmFile) = CredentialCodec.checkNilCodecOverwrite(path)
fun LoadProfileWithCodec(path: AmFile, codec: StorageCodec?): DeviceProfile? =
    CredentialCodec.loadProfileWithCodec(path, codec)
fun LoadProfileWithCodec(path: String, codec: StorageCodec?): DeviceProfile? =
    CredentialCodec.loadProfileWithCodec(AmFile(path), codec)
fun SaveProfileWithCodec(path: AmFile, profile: DeviceProfile, codec: StorageCodec?) =
    CredentialCodec.saveProfileWithCodec(path, profile, codec)
fun SaveProfileWithCodec(path: String, profile: DeviceProfile, codec: StorageCodec?) =
    CredentialCodec.saveProfileWithCodec(AmFile(path), profile, codec)
fun LoadStoreSessionWithCodec(path: AmFile, codec: StorageCodec?): StoreSession? =
    CredentialCodec.loadStoreSessionWithCodec(path, codec)
fun LoadStoreSessionWithCodec(path: String, codec: StorageCodec?): StoreSession? =
    CredentialCodec.loadStoreSessionWithCodec(AmFile(path), codec)
fun SaveRunSessionWithCodec(path: AmFile, session: StoreSession, codec: StorageCodec?) =
    CredentialCodec.saveRunSessionWithCodec(path, session, codec)
fun SaveRunSessionWithCodec(path: String, session: StoreSession, codec: StorageCodec?) =
    CredentialCodec.saveRunSessionWithCodec(AmFile(path), session, codec)
fun UpdateSessionAMPTokensWithCodec(path: AmFile, tokens: AMPTokens, codec: StorageCodec?): Boolean =
    CredentialCodec.updateSessionAmpTokensWithCodec(path, tokens, codec)
fun UpdateSessionAMPTokensWithCodec(path: String, tokens: AMPTokens, codec: StorageCodec?): Boolean =
    CredentialCodec.updateSessionAmpTokensWithCodec(AmFile(path), tokens, codec)
