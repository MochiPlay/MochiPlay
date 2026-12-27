package dev.mochiplay.app.player

import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.compose.sdl.icons.IconFont
import com.compose.sdl.text.NamedFont
import okio.FileSystem

@androidx.compose.runtime.Composable
internal actual fun rememberPlayerFonts(filesDir: String): dev.mochiplay.lyrics.LyricsFonts =
    androidx.compose.runtime.remember(filesDir) {
        val registered = mutableSetOf<String>()
        PlayerFonts { key ->
            val path = LyricsFontFiles.dir(filesDir) / "${key.face.resource}.ttf"
            val name = "lyrics-${key.face.resource}"
            if (name !in registered && FileSystem.SYSTEM.exists(path)) {
                IconFont.register(name, FileSystem.SYSTEM.read(path) { readByteArray() })
                registered += name
            }
            when {
                name in registered -> FontFamily(NamedFont(name, key.weight, variationSettings = key.settings))
                // SDL projects only the first NamedFont of a FontFamily. Pick the actual weight first.
                key.face == dev.mochiplay.lyrics.LyricsFace.Pro -> {
                    val spec = LyricsFontFiles.specs.first { it.weight == key.weight.weight }
                    FontFamily(NamedFont("mochiplay-${spec.fileName.substringBeforeLast('.')}", key.weight))
                }
                else -> null
            }
        }
    }

actual object LyricsFontStore {
    actual fun isInstalled(filesDir: String): Boolean = LyricsFontFiles.isInstalled(filesDir)

    actual suspend fun downloadFromApple(filesDir: String, onProgress: (Float) -> Unit): Result<Unit> =
        LyricsFontFiles.downloadAll(filesDir, onProgress)

    actual fun delete(filesDir: String) = LyricsFontFiles.deleteAll(filesDir)

    actual fun loadFontFamily(filesDir: String): FontFamily? {
        if (!LyricsFontFiles.isInstalled(filesDir)) return null
        return runCatching {
            val fonts = LyricsFontFiles.specs.map { spec ->
                val family = "mochiplay-${spec.fileName.substringBeforeLast('.')}"
                val bytes = FileSystem.SYSTEM.read(LyricsFontFiles.fileFor(filesDir, spec)) { readByteArray() }
                IconFont.register(family, bytes)
                NamedFont(family, FontWeight(spec.weight))
            }
            FontFamily(fonts)
        }.getOrNull()
    }
}
