package dev.mochiplay.lyrics

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em

/** Non-rounded faces in the player. CJK is resolved separately by the platform. */
enum class LyricsFace(val resource: String) {
    Pro("sf_pro_android_ui"), Armenian("sf_armenian"), Georgian("sf_georgian"), Hebrew("sf_hebrew"),
    Bangla("sf_bangla"), Devanagari("sf_devanagari"), Gujarati("sf_gujarati"), Gurmukhi("sf_gurmukhi"),
    Kannada("sf_kannada"), Malayalam("sf_malayalam"), Odia("sf_odia"), Tamil("sf_tamil"), Telugu("sf_telugu"),
    Arabic("sf_arabic"), Urdu("noto_nastaliq_urdu_ui"), UrduBold("noto_nastaliq_urdu_ui_bold"),
}

fun interface LyricsFonts {
    fun resolve(face: LyricsFace, weight: FontWeight, size: TextUnit): FontFamily?
}

private fun Char.isKana() = this in '\u3041'..'\u3096' || this in '\u30A1'..'\u30FA' ||
    this in '\u31F0'..'\u31FF' || this in '\uFF66'..'\uFF9D'
private fun Char.isHangul() = this in '\uAC00'..'\uD7A3' || this in '\u1100'..'\u11FF' || this in '\u3131'..'\u318E'
private fun Char.isHan() = this in '\u3400'..'\u9FFF' || this in '\uF900'..'\uFAFF'

// Infer Han-only lines from the same track, never from a translation or romanization track.
internal fun cjkHint(text: String): String? = when {
    text.any { it.isKana() } -> "ja"
    text.any { it.isHangul() } -> "ko"
    else -> null
}

internal fun lyricsLanguage(text: String, tag: String?, hint: String?): String? {
    val declared = tag?.trim()?.replace('_', '-')?.takeUnless { it.isBlank() || it.equals("und", true) }
    if (declared != null) return declared
    return cjkHint(text) ?: hint?.takeIf { text.any { it.isHan() } }
}

private fun faceFor(c: Char, urdu: Boolean, bold: Boolean): LyricsFace = when (c) {
    in '\u0530'..'\u058F', in '\uFB13'..'\uFB17' -> LyricsFace.Armenian
    in '\u10A0'..'\u10FF', in '\u1C90'..'\u1CBF', in '\u2D00'..'\u2D2F' -> LyricsFace.Georgian
    in '\u0590'..'\u05FF', in '\uFB1D'..'\uFB4F' -> LyricsFace.Hebrew
    in '\u0980'..'\u09FF' -> LyricsFace.Bangla
    in '\u0900'..'\u097F', in '\uA8E0'..'\uA8FF' -> LyricsFace.Devanagari
    in '\u0A80'..'\u0AFF' -> LyricsFace.Gujarati
    in '\u0A00'..'\u0A7F' -> LyricsFace.Gurmukhi
    in '\u0C80'..'\u0CFF' -> LyricsFace.Kannada
    in '\u0D00'..'\u0D7F' -> LyricsFace.Malayalam
    in '\u0B00'..'\u0B7F' -> LyricsFace.Odia
    in '\u0B80'..'\u0BFF' -> LyricsFace.Tamil
    in '\u0C00'..'\u0C7F' -> LyricsFace.Telugu
    in '\u0600'..'\u06FF', in '\u0750'..'\u077F', in '\u0870'..'\u08FF',
    in '\uFB50'..'\uFDFF', in '\uFE70'..'\uFEFC' -> when {
        !urdu -> LyricsFace.Arabic
        bold -> LyricsFace.UrduBold
        else -> LyricsFace.Urdu
    }
    else -> LyricsFace.Pro
}

internal data class LyricsTypeset(val text: AnnotatedString, val family: FontFamily?, val locales: LocaleList?)

@Composable
internal expect fun platformCjkFamily(language: String, weight: FontWeight): FontFamily?

@Composable
internal fun LyricsStyle.typeset(text: String, language: String?, size: TextUnit, weight: FontWeight): LyricsTypeset {
    val tag = language?.lowercase().orEmpty()
    val cjk = when (tag.substringBefore('-')) {
        "ja", "ko", "zh", "yue" -> tag
        else -> cjkHint(text).orEmpty()
    }
    val regional = if (cjk.isNotEmpty()) platformCjkFamily(cjk, weight) else null
    val urdu = LocaleList.current[0].language == "ur"
    return remember(text, language, size, weight, fonts, regional, urdu, fontFamily) {
        val primary = fonts?.resolve(LyricsFace.Pro, weight, size) ?: fontFamily
        val annotated = buildAnnotatedString {
            append(text)
            // Preserve the original UTF-16 ranges: timing, shaping and held-note layout all use this text.
            var start = 0
            var family: FontFamily? = null
            var untracked = false
            val boundaries = graphemeBoundaries(text)
            for (i in boundaries.indices) {
                val at = boundaries[i]
                val ch = text.getOrNull(at)
                val face = if (ch == null) LyricsFace.Pro else faceFor(ch, urdu, weight == FontWeight.Bold)
                val next = when {
                    face != LyricsFace.Pro -> fonts?.resolve(face, weight, size)
                    ch != null && (ch.isHan() || ch.isKana() || ch.isHangul() || ch in '\u3000'..'\u303F' ||
                        ch in '\u3099'..'\u30A0' || ch in '\u30FB'..'\u30FF' || ch in '\uFF01'..'\uFF9F') -> regional
                    else -> null
                }
                val noSpacing = when (face) {
                    LyricsFace.Pro, LyricsFace.Armenian, LyricsFace.Georgian, LyricsFace.Hebrew -> false
                    else -> true
                }
                if (next == family && untracked == noSpacing) continue
                if (family != null || untracked) {
                    addStyle(SpanStyle(fontFamily = family, letterSpacing = if (untracked) 0.em else TextUnit.Unspecified), start, at)
                }
                start = at
                family = next
                untracked = noSpacing
            }
        }
        LyricsTypeset(annotated, primary, language?.let(::LocaleList))
    }
}
