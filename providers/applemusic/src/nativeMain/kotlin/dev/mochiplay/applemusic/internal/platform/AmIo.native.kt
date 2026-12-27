package dev.mochiplay.applemusic.internal.platform

import dev.mochiplay.applemusic.internal.crypto.AmCrypto
import dev.mochiplay.applemusic.internal.crypto.AmEncoding
import okio.FileSystem
import okio.Path.Companion.toPath
import okio.SYSTEM

/** OS-specific full path normalization for paths that may not exist yet. */
internal expect fun amPlatformAbsolutePath(path: String): String

actual fun amCanonicalPath(path: String): String =
    try {
        FileSystem.SYSTEM.canonicalize(path.toPath()).toString()
    } catch (_: okio.IOException) {
        amAbsolutePath(path)
    }

actual fun amAbsolutePath(path: String): String = amPlatformAbsolutePath(path)

actual fun amFileSync(path: String) {
    // Okio FileHandle.flush() handles fsync / FlushFileBuffers on write handles.
}

actual fun amCreateTempFile(prefix: String, suffix: String, dir: AmFile): AmFile {
    dir.mkdirs()
    repeat(64) {
        val token = AmEncoding.toHex(AmCrypto.secureRandomBytes(8))
        val candidate = AmFile(dir, "$prefix$token$suffix")
        if (!candidate.exists()) {
            FileSystem.SYSTEM.openReadWrite(candidate.okioPath, mustCreate = true, mustExist = false).use { }
            return candidate
        }
    }
    throw AmIOException("Unable to create temp file in ${dir.path}")
}
