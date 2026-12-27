package dev.mochiplay.applemusic.account

import dev.mochiplay.applemusic.internal.platform.AmLock
import dev.mochiplay.applemusic.internal.platform.amSynchronized
import dev.mochiplay.applemusic.internal.platform.AmFile
import dev.mochiplay.applemusic.internal.platform.AmFileOutputStream
import dev.mochiplay.applemusic.internal.platform.use
import dev.mochiplay.applemusic.internal.platform.AmIOException

import dev.mochiplay.applemusic.internal.crypto.AmEncoding
import kotlinx.serialization.json.Json

private val accountName = Regex("""account-([0-9a-f]+)\.([0-9]+)\.json""")

/**
 * Blocking local store. Supply an app-private directory and an opaque local account ID.
 * Passing null for codec explicitly opts into plaintext storage. Use FileKey for credentials.
 * A session and its device profile are committed in the same file.
 */
private val accountLock = AmLock()

class AccountStore(directory: AmFile, private val codec: StorageCodec?) {
    private val root = directory.canonicalFile

    fun listAccountIds(): List<String> = amSynchronized(accountLock) {
        records().map { it.accountId }.distinct().sorted()
    }

    fun load(accountId: String): StoreSession? = amSynchronized(accountLock) {
        latest(accountId)?.let(::decode)
    }

    fun save(session: StoreSession) = amSynchronized(accountLock) {
        val current = latest(session.accountId)
        // Never replace a locked, damaged or foreign record, even with a fresh session.
        if (current != null) decode(current)
        commit(session, current)
    }

    fun updateAmpTokens(accountId: String, tokens: AMPTokens): StoreSession = amSynchronized(accountLock) {
        val current = latest(accountId) ?: throw NoSuchElementException("Unknown account")
        val updated = decode(current).copy(tokens = tokens)
        commit(updated, current)
        updated
    }

    fun remove(accountId: String): Boolean = amSynchronized(accountLock) {
        val versions = records().filter { it.accountId == accountId }.sortedBy { it.revision }
        val current = versions.lastOrNull() ?: return@amSynchronized false
        decode(current)
        // Delete stale generations before the live one so an interrupted deletion can't roll back a session.
        for (record in versions) {
            if (!record.file.delete()) throw AmIOException("Could not remove account")
        }
        true
    }

    private class Record(val file: AmFile, val accountId: String, val revision: Long)

    private fun records(): List<Record> {
        if (!root.exists()) return emptyList()
        val files = root.listFiles() ?: throw AmIOException("Cannot list account directory")
        return files.mapNotNull { file ->
            val (hex, number) = accountName.matchEntire(file.name)?.destructured ?: return@mapNotNull null
            if (hex.length !in 2..192 || hex.length % 2 != 0 || !file.isFile() || file.canonicalFile != file) {
                throw ErrCredentialCorrupt()
            }
            val id = AmEncoding.fromHex(hex).decodeToString()
            if (AmEncoding.toHex(id.encodeToByteArray()) != hex) throw ErrCredentialCorrupt()
            Record(file, id, number.toLongOrNull() ?: throw ErrCredentialCorrupt())
        }
    }

    private fun latest(accountId: String): Record? = records().filter { it.accountId == accountId }.maxByOrNull { it.revision }

    private fun decode(record: Record): StoreSession {
        val raw = record.file.readBytes()
        val plaintext = if (codec != null) {
            codec.open("amcore:session:${record.accountId}", raw)
        } else {
            if (isEncryptedEnvelope(raw)) throw ErrCredentialLocked()
            raw
        }
        try {
            val session = Json.decodeFromString(StoreSession.serializer(), plaintext.decodeToString())
            if (session.accountId != record.accountId) throw ErrCredentialCorrupt()
            return session
        } catch (_: IllegalArgumentException) {
            throw ErrCredentialCorrupt()
        } finally {
            plaintext.fill(0)
        }
    }

    private fun commit(session: StoreSession, current: Record?) {
        val id = session.accountId.encodeToByteArray()
        require(id.size in 1..96 && id.decodeToString() == session.accountId) { "Invalid local account ID" }
        val revision = (current?.revision ?: 0) + 1
        if (revision <= 0) throw ErrCredentialCorrupt()
        if (!root.isDirectory() && !root.mkdirs() && !root.isDirectory()) throw AmIOException("Cannot create account directory")
        // A fresh target avoids platform-specific rename-over-existing behaviour (notably on Windows).
        val target = AmFile(root, "account-${AmEncoding.toHex(id)}.$revision.json")
        val temp = AmFile.createTempFile(".account-", ".tmp", root)
        try {
            val plaintext = Json.encodeToString(StoreSession.serializer(), session).encodeToByteArray()
            try {
                val payload = codec?.seal("amcore:session:${session.accountId}", plaintext) ?: plaintext
                AmFileOutputStream(temp).use { stream ->
                    stream.write(payload)
                    stream.sync()
                }
            } finally {
                plaintext.fill(0)
            }
            if (target.exists() || !temp.renameTo(target)) throw AmIOException("Could not commit account")
            current?.file?.delete()
        } finally {
            temp.delete()
        }
    }
}
