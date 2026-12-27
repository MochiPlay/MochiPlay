package dev.mochiplay.applemusic.internal.platform

import java.io.File
import java.io.RandomAccessFile

actual fun amCanonicalPath(path: String): String = File(path).canonicalPath

actual fun amAbsolutePath(path: String): String = File(path).absolutePath

actual fun amFileSync(path: String) {
    RandomAccessFile(path, "rw").use { it.fd.sync() }
}

actual fun amCreateTempFile(prefix: String, suffix: String, dir: AmFile): AmFile {
    val d = File(dir.path)
    if (!d.isDirectory) d.mkdirs()
    return AmFile(File.createTempFile(prefix, suffix, d).path)
}
