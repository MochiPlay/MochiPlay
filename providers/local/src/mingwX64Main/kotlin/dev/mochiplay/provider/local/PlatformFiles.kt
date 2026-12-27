@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package dev.mochiplay.provider.local

import kotlinx.cinterop.*
import okio.FileSystem
import okio.Path.Companion.toPath
import platform.windows.GetFullPathNameW

// Keep the DOS/UNC path spelling used by java.io.File, including non-ASCII filenames.
internal actual fun platformCanonicalPath(path: String): String = memScoped {
    val capacity = GetFullPathNameW(path, 0u, null, null)
    check(capacity > 0u)
    val buffer = allocArray<UShortVar>(capacity.toInt())
    check(GetFullPathNameW(path, capacity, buffer, null) in 1u until capacity)
    buffer.toKString()
}

internal actual fun platformWriteText(path: String, value: String) {
    FileSystem.SYSTEM.write(path.toPath()) { writeUtf8(value) }
}

internal actual fun platformAtomicReplace(source: String, target: String) {
    FileSystem.SYSTEM.atomicMove(source.toPath(), target.toPath())
}
