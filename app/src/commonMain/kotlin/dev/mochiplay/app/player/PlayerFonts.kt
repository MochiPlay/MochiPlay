package dev.mochiplay.app.player

import androidx.compose.runtime.Composable
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import dev.mochiplay.lyrics.LyricsFace
import dev.mochiplay.lyrics.LyricsFonts
import kotlin.math.roundToInt

internal const val fontDownloadMessage = "从 Apple 官网下载四款 SF Pro Display（约 1.7 MB），用于界面和歌词。歌词会优先使用本机可用的 Apple Music 字体。中文、日文和韩文另按语言选字，不包含在下载中。可随时在设置中移除下载。"

@Composable
internal expect fun rememberPlayerFonts(filesDir: String): LyricsFonts

internal data class PlayerFace(val face: LyricsFace, val weight: FontWeight, val opticalSize: Int) {
    val variable get() = face != LyricsFace.Urdu && face != LyricsFace.UrduBold
    val settings get() = if (variable) FontVariation.Settings(
        FontVariation.weight(weight.weight), FontVariation.Setting("opsz", opticalSize.toFloat()),
    ) else FontVariation.Settings()
}

/** The app theme keeps its four downloaded weights. Only the player uses the optional local faces. */
internal class PlayerFonts(private val load: (PlayerFace) -> FontFamily?) : LyricsFonts {
    private val families = mutableMapOf<PlayerFace, FontFamily?>()
    override fun resolve(face: LyricsFace, weight: FontWeight, size: TextUnit): FontFamily? {
        val maxOpticalSize = if (face == LyricsFace.Arabic) 80 else 28
        val key = PlayerFace(face, weight, size.value.roundToInt().coerceIn(17, maxOpticalSize))
        if (key !in families) families[key] = load(key)
        return families[key]
    }
}
