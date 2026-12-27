package dev.mochiplay.provider.local

import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal actual fun platformCanonicalPath(path: String): String = java.io.File(path).canonicalPath

internal actual fun platformWriteText(path: String, value: String) {
    FileOutputStream(path).use { stream ->
        stream.write(value.toByteArray())
        stream.fd.sync()
    }
}

internal actual fun platformAtomicReplace(source: String, target: String) {
    Files.move(
        java.io.File(source).toPath(),
        java.io.File(target).toPath(),
        StandardCopyOption.ATOMIC_MOVE,
        StandardCopyOption.REPLACE_EXISTING
    )
}
