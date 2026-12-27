package dev.mochiplay.provider.local

import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath

private val fs = FileSystem.SYSTEM

internal class LocalFile private constructor(private val path: Path) {
    constructor(path: String) : this(path.toPath())
    constructor(parent: LocalFile, child: String) : this(parent.path / child)

    val exists: Boolean get() = fs.exists(path)

    fun readText(): String = fs.read(path) { readUtf8() }

    fun writeText(value: String) = platformWriteText(path.toString(), value)

    fun createDirectories() = fs.createDirectories(path)

    fun delete(): Boolean = try {
        fs.delete(path, mustExist = false)
        true
    } catch (_: Exception) {
        false
    }

    fun listFiles(): List<LocalFile> = fs.listOrNull(path).orEmpty().map(::LocalFile)

    fun atomicReplace(target: LocalFile) = platformAtomicReplace(path.toString(), target.path.toString())
}

internal fun canonicalFileIdentity(path: String): String {
    val resolved = platformCanonicalPath(path)
    return if (Path.DIRECTORY_SEPARATOR == "\\") resolved.lowercase() else resolved
}

internal fun readableFile(path: String): Boolean {
    val file = path.toPath()
    if (fs.metadataOrNull(file)?.isRegularFile != true) return false
    return try {
        fs.source(file).close()
        true
    } catch (_: Exception) {
        false
    }
}
