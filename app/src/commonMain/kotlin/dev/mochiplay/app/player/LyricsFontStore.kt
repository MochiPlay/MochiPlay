package dev.mochiplay.app.player

import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.font.FontFamily

@Immutable
sealed interface LyricsFontStatus {
    data object NotDownloaded : LyricsFontStatus
    data class Downloading(val progress: Float) : LyricsFontStatus
    data object Ready : LyricsFontStatus
    data class Failed(val reason: String) : LyricsFontStatus
}

/** Manages optional user-consented download and local caching of Apple SF Pro Display lyrics font. */
expect object LyricsFontStore {
    fun isInstalled(filesDir: String): Boolean
    suspend fun downloadFromApple(filesDir: String, onProgress: (Float) -> Unit): Result<Unit>
    fun delete(filesDir: String)
    fun loadFontFamily(filesDir: String): FontFamily?
}
