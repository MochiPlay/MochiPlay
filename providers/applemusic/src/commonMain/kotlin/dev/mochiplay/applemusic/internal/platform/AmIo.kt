package dev.mochiplay.applemusic.internal.platform

import okio.Closeable
import okio.EOFException
import okio.FileHandle
import okio.FileNotFoundException
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.SYSTEM
import okio.buffer

typealias AmIOException = IOException
typealias AmEOFException = EOFException
typealias AmFileNotFoundException = FileNotFoundException

expect fun amCanonicalPath(path: String): String

expect fun amAbsolutePath(path: String): String

expect fun amFileSync(path: String)

expect fun amCreateTempFile(prefix: String, suffix: String, dir: AmFile): AmFile

/** Minimal cross-platform file abstraction backed by Okio `FileSystem.SYSTEM`. */
class AmFile(path: String) {
    constructor(parent: AmFile, child: String) : this(joinPath(parent.path, child))
    constructor(parent: String, child: String) : this(joinPath(parent, child))

    val path: String = path

    val okioPath: Path get() = path.toPath()

    val name: String get() = okioPath.name

    val parent: String? get() = okioPath.parent?.toString()

    val parentFile: AmFile? get() = okioPath.parent?.let { AmFile(it.toString()) }

    val absolutePath: String get() = amAbsolutePath(path)

    val absoluteFile: AmFile get() = AmFile(absolutePath)

    val canonicalPath: String get() = amCanonicalPath(path)

    val canonicalFile: AmFile get() = AmFile(canonicalPath)

    fun exists(): Boolean = FileSystem.SYSTEM.exists(okioPath)

    fun isDirectory(): Boolean = FileSystem.SYSTEM.metadataOrNull(okioPath)?.isDirectory == true

    fun isFile(): Boolean = FileSystem.SYSTEM.metadataOrNull(okioPath)?.isRegularFile == true

    fun length(): Long = FileSystem.SYSTEM.metadataOrNull(okioPath)?.size ?: 0L

    fun lastModified(): Long = FileSystem.SYSTEM.metadataOrNull(okioPath)?.lastModifiedAtMillis ?: 0L

    fun mkdirs(): Boolean {
        return try {
            FileSystem.SYSTEM.createDirectories(okioPath)
            isDirectory()
        } catch (_: IOException) {
            isDirectory()
        }
    }

    fun listFiles(): Array<AmFile>? {
        return try {
            if (!isDirectory()) null
            else FileSystem.SYSTEM.list(okioPath).map { AmFile(it.toString()) }.toTypedArray()
        } catch (_: IOException) {
            null
        }
    }

    fun list(): Array<String>? = listFiles()?.map { it.name }?.toTypedArray()

    fun delete(): Boolean {
        return try {
            if (!exists()) return false
            FileSystem.SYSTEM.delete(okioPath, mustExist = false)
            !exists()
        } catch (_: IOException) {
            false
        }
    }

    fun deleteRecursively(): Boolean {
        return try {
            FileSystem.SYSTEM.deleteRecursively(okioPath, mustExist = false)
            true
        } catch (_: IOException) {
            false
        }
    }

    fun renameTo(dest: AmFile): Boolean {
        return try {
            FileSystem.SYSTEM.atomicMove(okioPath, dest.okioPath)
            true
        } catch (_: IOException) {
            try {
                dest.delete()
                FileSystem.SYSTEM.atomicMove(okioPath, dest.okioPath)
                true
            } catch (_: IOException) {
                false
            }
        }
    }

    fun resolve(child: String): AmFile = AmFile(this, child)

    fun readBytes(): ByteArray = FileSystem.SYSTEM.read(okioPath) { readByteArray() }

    fun writeBytes(data: ByteArray) {
        parentFile?.mkdirs()
        FileSystem.SYSTEM.write(okioPath) { write(data) }
    }

    fun readText(): String = FileSystem.SYSTEM.read(okioPath) { readUtf8() }

    fun writeText(text: String) {
        parentFile?.mkdirs()
        FileSystem.SYSTEM.write(okioPath) { writeUtf8(text) }
    }

    fun copyTo(target: AmFile, overwrite: Boolean = false, bufferSize: Int = 64 * 1024): AmFile {
        if (target.exists()) {
            if (!overwrite) throw AmIOException("Destination already exists: ${target.path}")
            target.delete()
        }
        target.parentFile?.mkdirs()
        AmFileInputStream(this).use { input ->
            AmFileOutputStream(target).use { output ->
                val buf = ByteArray(bufferSize)
                while (true) {
                    val n = input.read(buf, 0, buf.size)
                    if (n < 0) break
                    output.write(buf, 0, n)
                }
                output.flush()
            }
        }
        return target
    }

    override fun equals(other: Any?): Boolean = other is AmFile && path == other.path
    override fun hashCode(): Int = path.hashCode()
    override fun toString(): String = path

    companion object {
        fun createTempFile(prefix: String, suffix: String, directory: AmFile): AmFile =
            amCreateTempFile(prefix, suffix, directory)
    }
}

private fun joinPath(parent: String, child: String): String {
    if (parent.isEmpty()) return child
    if (child.isEmpty()) return parent
    val trimmedParent = parent.trimEnd('/', '\\')
    val trimmedChild = child.trimStart('/', '\\')
    val sep = if (parent.contains('\\') && !parent.contains('/')) '\\' else '/'
    return "$trimmedParent$sep$trimmedChild"
}

/** Platform-agnostic input stream matching the subset of `java.io.InputStream` used in applemusic. */
abstract class AmInputStream : Closeable {
    abstract fun read(): Int

    open fun read(b: ByteArray, off: Int = 0, len: Int = b.size - off): Int {
        if (len == 0) return 0
        val first = read()
        if (first < 0) return -1
        b[off] = first.toByte()
        var i = 1
        while (i < len) {
            val c = read()
            if (c < 0) break
            b[off + i] = c.toByte()
            i++
        }
        return i
    }

    open fun skip(n: Long): Long {
        if (n <= 0L) return 0L
        var remaining = n
        val buf = ByteArray(minOf(remaining, 8192L).toInt())
        while (remaining > 0L) {
            val r = read(buf, 0, minOf(remaining, buf.size.toLong()).toInt())
            if (r <= 0) break
            remaining -= r
        }
        return n - remaining
    }

    open fun readAllBytes(): ByteArray {
        val out = AmByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (true) {
            val r = read(buf, 0, buf.size)
            if (r < 0) break
            out.write(buf, 0, r)
        }
        return out.toByteArray()
    }

    fun readBytes(): ByteArray = readAllBytes()

    override fun close() {}
}

/** Platform-agnostic output stream matching the subset of `java.io.OutputStream` used in applemusic. */
abstract class AmOutputStream : Closeable {
    abstract fun write(b: Int)

    open fun write(b: ByteArray, off: Int = 0, len: Int = b.size - off) {
        for (i in off until off + len) write(b[i].toInt() and 0xFF)
    }

    open fun flush() {}

    override fun close() {}
}

class AmByteArrayInputStream(
    private val buf: ByteArray,
    offset: Int = 0,
    length: Int = buf.size - offset,
) : AmInputStream() {
    private var pos = offset
    private val count = minOf(offset + length, buf.size)

    override fun read(): Int = if (pos < count) buf[pos++].toInt() and 0xFF else -1

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (pos >= count) return -1
        if (len <= 0) return 0
        val avail = minOf(len, count - pos)
        buf.copyInto(b, off, pos, pos + avail)
        pos += avail
        return avail
    }

    override fun skip(n: Long): Long {
        if (n <= 0L) return 0L
        val k = minOf(n, (count - pos).toLong()).toInt()
        pos += k
        return k.toLong()
    }

    fun available(): Int = count - pos
}

class AmByteArrayOutputStream(initialCapacity: Int = 32) : AmOutputStream() {
    private var buf = ByteArray(maxOf(0, initialCapacity))
    private var count = 0

    private fun ensureCapacity(minCapacity: Int) {
        if (minCapacity <= buf.size) return
        val newCap = maxOf(minCapacity, if (buf.isEmpty()) 32 else buf.size * 2)
        buf = buf.copyOf(newCap)
    }

    override fun write(b: Int) {
        ensureCapacity(count + 1)
        buf[count++] = b.toByte()
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        if (len <= 0) return
        ensureCapacity(count + len)
        b.copyInto(buf, count, off, off + len)
        count += len
    }

    fun size(): Int = count

    fun reset() {
        count = 0
    }

    fun toByteArray(): ByteArray = buf.copyOf(count)
}

class AmBufferedInputStream(
    private val input: AmInputStream,
    bufferSize: Int = 8192,
) : AmInputStream() {
    private val buf = ByteArray(maxOf(1, bufferSize))
    private var pos = 0
    private var count = 0

    private fun fill() {
        pos = 0
        val n = input.read(buf, 0, buf.size)
        count = if (n > 0) n else 0
    }

    override fun read(): Int {
        if (pos >= count) {
            fill()
            if (pos >= count) return -1
        }
        return buf[pos++].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len <= 0) return 0
        val avail = count - pos
        if (avail <= 0) {
            if (len >= buf.size) return input.read(b, off, len)
            fill()
            val after = count - pos
            if (after <= 0) return -1
            val n = minOf(len, after)
            buf.copyInto(b, off, pos, pos + n)
            pos += n
            return n
        }
        val n = minOf(len, avail)
        buf.copyInto(b, off, pos, pos + n)
        pos += n
        return n
    }

    override fun close() = input.close()
}

class AmBufferedOutputStream(
    private val output: AmOutputStream,
    bufferSize: Int = 8192,
) : AmOutputStream() {
    private val buf = ByteArray(maxOf(1, bufferSize))
    private var count = 0

    private fun flushBuffer() {
        if (count > 0) {
            output.write(buf, 0, count)
            count = 0
        }
    }

    override fun write(b: Int) {
        if (count >= buf.size) flushBuffer()
        buf[count++] = b.toByte()
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        if (len >= buf.size) {
            flushBuffer()
            output.write(b, off, len)
            return
        }
        if (len > buf.size - count) flushBuffer()
        b.copyInto(buf, count, off, off + len)
        count += len
    }

    override fun flush() {
        flushBuffer()
        output.flush()
    }

    override fun close() {
        try {
            flush()
        } finally {
            output.close()
        }
    }
}

class AmFileInputStream(val file: AmFile) : AmInputStream() {
    private val handle: FileHandle = FileSystem.SYSTEM.openReadOnly(file.okioPath)
    private var pos = 0L

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len <= 0) return 0
        val n = handle.read(pos, b, off, len)
        if (n < 0) return -1
        pos += n
        return n
    }

    override fun skip(n: Long): Long {
        if (n <= 0L) return 0L
        val size = handle.size()
        val target = minOf(size, pos + n)
        val skipped = (target - pos).coerceAtLeast(0L)
        pos += skipped
        return skipped
    }

    override fun close() = handle.close()
}

class AmFileOutputStream(val file: AmFile, append: Boolean = false) : AmOutputStream() {
    private val handle: FileHandle
    private var pos: Long

    init {
        file.parentFile?.mkdirs()
        if (append) {
            handle = FileSystem.SYSTEM.openReadWrite(file.okioPath, mustCreate = false, mustExist = false)
            pos = handle.size()
        } else {
            // Truncate via empty sink write instead of handle.resize(0L): okio-mingwX64 3.18.2
            // throws ERROR_ALREADY_EXISTS in WindowsFileHandle.protectedResize(0L) and leaks the handle.
            FileSystem.SYSTEM.write(file.okioPath) {}
            handle = FileSystem.SYSTEM.openReadWrite(file.okioPath, mustCreate = false, mustExist = false)
            pos = 0L
        }
    }

    override fun write(b: Int) {
        val one = byteArrayOf(b.toByte())
        write(one, 0, 1)
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        if (len <= 0) return
        handle.write(pos, b, off, len)
        pos += len
    }

    fun sync() {
        handle.flush()
    }

    override fun flush() = handle.flush()

    override fun close() {
        try {
            handle.flush()
        } finally {
            handle.close()
        }
    }
}

/** Cross-platform random access file backed by Okio `FileHandle`. */
class AmRandomAccessFile(val file: AmFile, mode: String) : Closeable {
    private val readWrite = mode.contains('w')
    private var handle: FileHandle = if (readWrite) {
        file.parentFile?.mkdirs()
        FileSystem.SYSTEM.openReadWrite(file.okioPath, mustCreate = false, mustExist = false)
    } else {
        FileSystem.SYSTEM.openReadOnly(file.okioPath)
    }
    var filePointer: Long = 0L
        private set

    fun seek(pos: Long) {
        require(pos >= 0L) { "Negative seek offset: $pos" }
        filePointer = pos
    }

    fun length(): Long = handle.size()

    fun setLength(newLength: Long) {
        if (readWrite && newLength == 0L && amIsWindows()) {
            // Avoid okio-mingwX64 3.18.2 WindowsFileHandle.protectedResize(0L) ERROR_ALREADY_EXISTS bug.
            handle.close()
            FileSystem.SYSTEM.write(file.okioPath) {}
            handle = FileSystem.SYSTEM.openReadWrite(file.okioPath, mustCreate = false, mustExist = false)
        } else {
            handle.resize(newLength)
        }
        if (filePointer > newLength) filePointer = newLength
    }

    fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
    }

    fun read(b: ByteArray, off: Int = 0, len: Int = b.size - off): Int {
        if (len <= 0) return 0
        val n = handle.read(filePointer, b, off, len)
        if (n < 0) return -1
        filePointer += n
        return n
    }

    fun readFully(b: ByteArray, off: Int = 0, len: Int = b.size - off) {
        var total = 0
        while (total < len) {
            val n = read(b, off + total, len - total)
            if (n < 0) throw EOFException("Unexpected EOF")
            total += n
        }
    }

    fun write(b: Int) {
        write(byteArrayOf(b.toByte()), 0, 1)
    }

    fun write(b: ByteArray, off: Int = 0, len: Int = b.size - off) {
        if (len <= 0) return
        handle.write(filePointer, b, off, len)
        filePointer += len
    }

    fun readInt(): Int {
        val b = ByteArray(4)
        readFully(b)
        return ((b[0].toInt() and 0xFF) shl 24) or
            ((b[1].toInt() and 0xFF) shl 16) or
            ((b[2].toInt() and 0xFF) shl 8) or
            (b[3].toInt() and 0xFF)
    }

    fun writeInt(v: Int) {
        write(
            byteArrayOf(
                (v ushr 24).toByte(),
                (v ushr 16).toByte(),
                (v ushr 8).toByte(),
                v.toByte(),
            )
        )
    }

    fun flush() = handle.flush()

    override fun close() = handle.close()
}

inline fun <T : Closeable?, R> T.use(block: (T) -> R): R {
    var closed = false
    try {
        return block(this)
    } catch (e: Throwable) {
        closed = true
        try {
            this?.close()
        } catch (suppressed: Throwable) {
            e.addSuppressed(suppressed)
        }
        throw e
    } finally {
        if (!closed) this?.close()
    }
}

fun amAtomicReplace(source: AmFile, target: AmFile) {
    target.parentFile?.mkdirs()
    try {
        FileSystem.SYSTEM.atomicMove(source.okioPath, target.okioPath)
    } catch (_: IOException) {
        var backup: AmFile? = null
        try {
            if (target.exists()) {
                val b = AmFile(target.parentFile ?: AmFile("."), ".${target.name}.bak-${amNanoTime()}")
                if (target.renameTo(b)) backup = b
            }
            if (!source.renameTo(target)) {
                backup?.renameTo(target)
                throw IOException("Cannot replace ${target.name}")
            }
        } finally {
            backup?.delete()
        }
    }
}

fun ByteArray.amInputStream(): AmByteArrayInputStream = AmByteArrayInputStream(this)

/** Encodes a local filesystem path as an RFC 8089 `file://` URI (supports POSIX and Windows paths). */
fun amFileToUri(file: AmFile): String {
    val norm = file.absolutePath.replace('\\', '/')
    val prefixed = if (norm.startsWith("/")) norm else "/$norm"
    val sb = StringBuilder("file://")
    for (b in prefixed.encodeToByteArray()) {
        val c = b.toInt() and 0xFF
        val safe = (c in 'a'.code..'z'.code) || (c in 'A'.code..'Z'.code) || (c in '0'.code..'9'.code) ||
            c == '/'.code || c == ':'.code || c == '-'.code || c == '_'.code || c == '.'.code || c == '~'.code
        if (safe) {
            sb.append(c.toChar())
        } else {
            sb.append('%').append(amHexUpper(c, 2))
        }
    }
    return sb.toString()
}
