package dev.mochiplay.lyrics

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.text.platform.SystemFont
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.FontStyle

@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
@Composable
internal actual fun platformCjkFamily(language: String, weight: FontWeight): FontFamily? {
    if (language.substringBefore('-') == "ja") {
        val bytes = japaneseFontBytes() ?: return null
        return remember(bytes, weight) {
            FontFamily(Font("lyrics-jp-${weight.weight}", bytes, weight,
                variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight))))
        }
    }
    return remember(language, weight) {
        cjkFamilies(language).firstOrNull { name ->
            FontMgr.default.matchFamilyStyle(name, FontStyle.NORMAL)?.use { true } == true
        }?.let { FontFamily(SystemFont(it, weight)) }
    }
}
