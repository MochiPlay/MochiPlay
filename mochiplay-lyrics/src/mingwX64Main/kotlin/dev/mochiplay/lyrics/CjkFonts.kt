package dev.mochiplay.lyrics

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import com.compose.sdl.icons.IconFont
import com.compose.sdl.text.NamedFont
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.FontStyle

private const val japaneseName = "lyrics-noto-sans-jp"

internal fun japaneseFamily(bytes: ByteArray, weight: FontWeight): FontFamily {
    IconFont.register(japaneseName, bytes)
    return FontFamily(NamedFont(japaneseName, weight, variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight))))
}

@Composable
internal actual fun platformCjkFamily(language: String, weight: FontWeight): FontFamily? {
    if (language.substringBefore('-') == "ja") {
        val bytes = japaneseFontBytes() ?: return null
        return remember(bytes, weight) { japaneseFamily(bytes, weight) }
    }
    return remember(language, weight) {
        cjkFamilies(language).firstOrNull { name ->
            FontMgr.default.matchFamilyStyle(name, FontStyle.NORMAL)?.also { it.close() } != null
        }?.let { FontFamily(NamedFont(it, weight)) }
    }
}
