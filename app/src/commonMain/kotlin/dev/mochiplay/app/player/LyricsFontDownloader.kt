package dev.mochiplay.app.player

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.prepareGet
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath

internal object LyricsFontFiles {
    data class Spec(val fileName: String, val url: String, val weight: Int)

    val specs = listOf(
        Spec("sf-pro-display_regular.ttf", "https://www.apple.com/wss/fonts/SF-Pro-Display/v3/sf-pro-display_regular.ttf", 400),
        Spec("sf-pro-display_medium.ttf", "https://www.apple.com/wss/fonts/SF-Pro-Display/v3/sf-pro-display_medium.ttf", 500),
        Spec("sf-pro-display_semibold.ttf", "https://www.apple.com/wss/fonts/SF-Pro-Display/v3/sf-pro-display_semibold.ttf", 600),
        Spec("sf-pro-display_bold.ttf", "https://www.apple.com/wss/fonts/SF-Pro-Display/v3/sf-pro-display_bold.ttf", 700),
    )
    private val fs = FileSystem.SYSTEM
    private val client = HttpClient {
        install(HttpTimeout) {
            connectTimeoutMillis = 15_000
            requestTimeoutMillis = 45_000
            socketTimeoutMillis = 30_000
        }
    }

    fun dir(filesDir: String): Path = "$filesDir/fonts/sf-pro".toPath()
    fun fileFor(filesDir: String, spec: Spec): Path = dir(filesDir) / spec.fileName

    fun isInstalled(filesDir: String): Boolean = specs.all { spec ->
        val file = fileFor(filesDir, spec)
        val metadata = fs.metadataOrNull(file)
        metadata?.isRegularFile == true && (metadata.size ?: 0L) > 100_000L && hasValidFontHeader(file)
    }

    fun deleteAll(filesDir: String) {
        val folder = dir(filesDir)
        if (!fs.exists(folder)) return
        // Imported player faces cannot be restored by the Display download.
        specs.forEach { fs.delete(fileFor(filesDir, it), mustExist = false) }
        if (fs.list(folder).isEmpty()) fs.delete(folder, mustExist = false)
    }

    suspend fun downloadAll(filesDir: String, onProgress: (Float) -> Unit): Result<Unit> = try {
        val folder = dir(filesDir)
        fs.createDirectories(folder)
        val totalFiles = specs.size.toFloat()
        specs.forEachIndexed { index, spec ->
            currentCoroutineContext().ensureActive()
            val target = fileFor(filesDir, spec)
            val temp = folder / "${spec.fileName}.tmp"
            try {
                client.prepareGet(spec.url) {
                    header(HttpHeaders.Referrer, "https://www.apple.com/")
                    header(HttpHeaders.UserAgent, "Mozilla/5.0")
                }.execute { response ->
                    check(response.status.value in 200..299) { "HTTP ${response.status.value} (${spec.fileName})" }
                    val totalBytes = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()?.takeIf { it > 0L } ?: 420_000L
                    var downloaded = 0L
                    val channel = response.bodyAsChannel()
                    fs.write(temp) {
                        val buffer = ByteArray(16 * 1024)
                        while (!channel.isClosedForRead) {
                            currentCoroutineContext().ensureActive()
                            val count = channel.readAvailable(buffer)
                            if (count < 0) break
                            if (count == 0) continue
                            write(buffer, 0, count)
                            downloaded += count
                            val fraction = (downloaded.toFloat() / totalBytes).coerceIn(0f, 1f)
                            onProgress(((index + fraction) / totalFiles).coerceIn(0f, 0.99f))
                        }
                    }
                }
                check((fs.metadata(temp).size ?: 0L) >= 100_000L && hasValidFontHeader(temp)) {
                    "无效字体文件 (${spec.fileName})"
                }
                fs.delete(target, mustExist = false)
                fs.atomicMove(temp, target)
            } finally {
                fs.delete(temp, mustExist = false)
            }
        }
        onProgress(1f)
        Result.success(Unit)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Throwable) {
        Result.failure(failure)
    }

    private fun hasValidFontHeader(file: Path): Boolean = runCatching {
        fs.read(file) {
            val header = readByteArray(4)
            header.contentEquals(byteArrayOf(0, 1, 0, 0)) || header.contentEquals(byteArrayOf(79, 84, 84, 79))
        }
    }.getOrDefault(false)
}
