package dev.mochiplay.app.player

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

internal object LyricsFontFiles {
    data class Spec(val fileName: String, val url: String, val weight: Int)

    // Official Apple CDN TrueType fonts (~1.67 MB total). Sent with apple.com Referer.
    val specs = listOf(
        Spec(
            fileName = "sf-pro-display_regular.ttf",
            url = "https://www.apple.com/wss/fonts/SF-Pro-Display/v3/sf-pro-display_regular.ttf",
            weight = 400,
        ),
        Spec(
            fileName = "sf-pro-display_medium.ttf",
            url = "https://www.apple.com/wss/fonts/SF-Pro-Display/v3/sf-pro-display_medium.ttf",
            weight = 500,
        ),
        Spec(
            fileName = "sf-pro-display_semibold.ttf",
            url = "https://www.apple.com/wss/fonts/SF-Pro-Display/v3/sf-pro-display_semibold.ttf",
            weight = 600,
        ),
        Spec(
            fileName = "sf-pro-display_bold.ttf",
            url = "https://www.apple.com/wss/fonts/SF-Pro-Display/v3/sf-pro-display_bold.ttf",
            weight = 700,
        ),
    )

    fun dir(filesDir: String): File = File(filesDir, "fonts/sf-pro")

    fun fileFor(filesDir: String, spec: Spec): File = File(dir(filesDir), spec.fileName)

    fun isInstalled(filesDir: String): Boolean =
        specs.all { spec ->
            val f = fileFor(filesDir, spec)
            f.isFile && f.length() > 100_000L && hasValidFontHeader(f)
        }

    fun deleteAll(filesDir: String) {
        val folder = dir(filesDir)
        if (folder.exists()) {
            folder.listFiles()?.forEach { it.delete() }
            folder.delete()
        }
    }

    suspend fun downloadAll(filesDir: String, onProgress: (Float) -> Unit): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val folder = dir(filesDir).apply { mkdirs() }
            val totalFiles = specs.size.toFloat()
            specs.forEachIndexed { index, spec ->
                val target = File(folder, spec.fileName)
                val tmp = File(folder, "${spec.fileName}.tmp")
                val conn = (URL(spec.url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    instanceFollowRedirects = true
                    setRequestProperty("Referer", "https://www.apple.com/")
                    setRequestProperty("User-Agent", "Mozilla/5.0")
                }
                try {
                    val code = conn.responseCode
                    if (code !in 200..299) {
                        error("HTTP $code (${spec.fileName})")
                    }
                    val totalBytes = conn.contentLengthLong.takeIf { it > 0L } ?: 420_000L
                    var downloaded = 0L
                    conn.inputStream.use { input ->
                        tmp.outputStream().use { output ->
                            val buf = ByteArray(16 * 1024)
                            while (true) {
                                val read = input.read(buf)
                                if (read <= 0) break
                                output.write(buf, 0, read)
                                downloaded += read
                                val fileFrac = (downloaded.toFloat() / totalBytes).coerceIn(0f, 1f)
                                onProgress(((index + fileFrac) / totalFiles).coerceIn(0f, 0.99f))
                            }
                        }
                    }
                    if (tmp.length() < 100_000L || !hasValidFontHeader(tmp)) {
                        tmp.delete()
                        error("无效字体文件 (${spec.fileName})")
                    }
                    if (target.exists()) target.delete()
                    if (!tmp.renameTo(target)) {
                        tmp.copyTo(target, overwrite = true)
                        tmp.delete()
                    }
                } catch (e: Throwable) {
                    tmp.delete()
                    throw e
                } finally {
                    conn.disconnect()
                }
            }
            onProgress(1f)
        }
    }

    private fun hasValidFontHeader(file: File): Boolean = runCatching {
        file.inputStream().use { input ->
            val hdr = ByteArray(4)
            if (input.read(hdr) != 4) return false
            val ttf = hdr[0] == 0.toByte() && hdr[1] == 1.toByte() && hdr[2] == 0.toByte() && hdr[3] == 0.toByte()
            val otf = hdr[0] == 'O'.code.toByte() && hdr[1] == 'T'.code.toByte() && hdr[2] == 'T'.code.toByte() && hdr[3] == 'O'.code.toByte()
            ttf || otf
        }
    }.getOrDefault(false)
}
