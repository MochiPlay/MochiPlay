package dev.mochiplay.provider.local

import android.system.Os
import java.io.FileOutputStream

internal actual fun platformCanonicalPath(path: String): String = java.io.File(path).canonicalPath

internal actual fun platformWriteText(path: String, value: String) {
    FileOutputStream(path).use { stream ->
        stream.write(value.toByteArray())
        stream.fd.sync()
    }
}

internal actual fun platformAtomicReplace(source: String, target: String) {
    Os.rename(source, target)
}
