package dev.mochiplay.app.player

import android.graphics.Typeface
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.Typeface as ComposeTypeface
import androidx.compose.ui.text.font.Font

@androidx.compose.runtime.Composable
internal actual fun rememberPlayerFonts(filesDir: String): dev.mochiplay.lyrics.LyricsFonts {
    val context = androidx.compose.ui.platform.LocalContext.current
    return androidx.compose.runtime.remember(context, filesDir) {
        val appleMusic = "com.apple.android.music"
        val resources = try {
            context.packageManager.getResourcesForApplication(appleMusic)
        } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
            null
        }
        PlayerFonts { key ->
            if (resources == null || android.os.Build.VERSION.SDK_INT < 29) return@PlayerFonts null
            val id = resources.getIdentifier(key.face.resource, "font", appleMusic)
            if (id == 0) return@PlayerFonts null
            val builder = android.graphics.fonts.Font.Builder(resources, id).setWeight(key.weight.weight)
            if (key.variable) builder.setFontVariationSettings("'wght' ${key.weight.weight}, 'opsz' ${key.opticalSize}")
            val font = builder.build()
            val family = android.graphics.fonts.FontFamily.Builder(font).build()
            val typeface = Typeface.CustomFallbackBuilder(family).setStyle(font.style).build()
            FontFamily(ComposeTypeface(typeface))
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
                val weight = when (spec.weight) {
                    500 -> FontWeight.Medium
                    600 -> FontWeight.SemiBold
                    700 -> FontWeight.Bold
                    else -> FontWeight.Normal
                }
                Font(file = java.io.File(LyricsFontFiles.fileFor(filesDir, spec).toString()), weight = weight)
            }
            FontFamily(fonts)
        }.getOrNull() ?: runCatching {
            val bold = LyricsFontFiles.fileFor(filesDir, LyricsFontFiles.specs.last()).toString()
            FontFamily(ComposeTypeface(Typeface.createFromFile(bold)))
        }.getOrNull()
    }
}
