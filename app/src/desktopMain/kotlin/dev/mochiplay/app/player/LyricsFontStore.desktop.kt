package dev.mochiplay.app.player

import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font

actual object LyricsFontStore {
    actual fun isInstalled(filesDir: String): Boolean = LyricsFontFiles.isInstalled(filesDir)

    actual suspend fun downloadFromApple(filesDir: String, onProgress: (Float) -> Unit): Result<Unit> =
        LyricsFontFiles.downloadAll(filesDir, onProgress)

    actual fun delete(filesDir: String) = LyricsFontFiles.deleteAll(filesDir)

    actual fun loadFontFamily(filesDir: String): FontFamily? {
        if (!LyricsFontFiles.isInstalled(filesDir)) return null
        return runCatching {
            val fonts = LyricsFontFiles.specs.map { spec ->
                val weight = when (spec.weight) {
                    500 -> FontWeight.Medium
                    600 -> FontWeight.SemiBold
                    700 -> FontWeight.Bold
                    else -> FontWeight.Normal
                }
                Font(file = LyricsFontFiles.fileFor(filesDir, spec), weight = weight)
            }
            FontFamily(fonts)
        }.getOrNull()
    }
}
