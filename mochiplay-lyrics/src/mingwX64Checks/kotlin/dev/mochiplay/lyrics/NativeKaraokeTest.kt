package dev.mochiplay.lyrics

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.compose.sdl.text.namedFontFamily
import dev.mochiplay.lyrics.resources.Res
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertTrue

class NativeKaraokeTest {
    private class Scene(
        lyrics: String, val width: Int, align: TextAlign = TextAlign.Left, weight: FontWeight = FontWeight.Bold,
    ) {
        private val density = Density(1f)
        private val measurer = TextMeasurer(createFontFamilyResolver(), density, LayoutDirection.Ltr)
        private val line = LyricsParser.parse(lyrics).lines.single()
        private val text = buildAnnotatedString {
            append(line.text)
            val family = when {
                line.language == "ja" -> japaneseFamily(runBlocking { Res.readBytes("files/NotoSansJP.ttf") }, weight)
                line.text.first().code > 127 -> namedFontFamily("Microsoft YaHei", weight)
                else -> namedFontFamily("Segoe UI", weight)
            }
            addStyle(SpanStyle(fontFamily = family), 0, line.words.first().endOffset)
        }
        val layout = measurer.measure(
            text,
            TextStyle(color = Color.White, fontSize = 34.sp, fontWeight = weight, lineHeight = 1.18.em, textAlign = align),
            constraints = Constraints.fixedWidth(width),
        )
        private val karaoke = KaraokeLayout(line, layout, LyricsStyle(), measurer, 30f, 2f, 5f)

        fun frame(ms: Long): IntArray {
            val bitmap = ImageBitmap(width, layout.size.height)
            CanvasDrawScope().draw(density, LayoutDirection.Ltr, Canvas(bitmap), Size(width.toFloat(), bitmap.height.toFloat())) {
                with(karaoke) { drawLyrics(ms) }
            }
            val pixels = IntArray(width * bitmap.height)
            bitmap.readPixels(pixels)
            return pixels
        }

        fun peak(frame: IntArray, index: Int): Int {
            val box = layout.getBoundingBox(index)
            val left = box.left.toInt().coerceAtLeast(0)
            val right = box.right.toInt().coerceAtMost(width)
            val top = box.top.toInt().coerceAtLeast(0)
            val bottom = box.bottom.toInt().coerceAtMost(layout.size.height)
            return (top until bottom).maxOf { y -> (left until right).maxOf { x -> frame[y * width + x] ushr 24 } }
        }
    }

    @Test
    fun japaneseFontUsesTheRequestedWeight() {
        val song = "[00:00]<00:00>夕暮れの街を歩く骨直<00:02>"
        fun coverage(weight: FontWeight): Int {
            val scene = Scene(song, 360, weight = weight)
            return scene.frame(2000).sumOf { it ushr 24 }
        }
        val regular = coverage(FontWeight.Normal)
        val bold = coverage(FontWeight.Bold)
        assertTrue(bold > regular, "Japanese glyph coverage: regular=$regular, bold=$bold")
    }

    @Test
    fun sweepSurvivesWrappingAndSeekingWithStyledText() {
        for (token in listOf("MMMMMMMM", "风拂过漫长的街道", "夕暮れの街を歩く")) {
            val scene = Scene("[00:00]<00:00>$token<00:02>", 180)
            assertTrue(scene.layout.lineCount >= 2)
            val start = scene.frame(0)
            val early = scene.frame(440)
            val wrap = scene.frame(1260)
            val end = scene.frame(2000)
            assertTrue(scene.peak(start, 0) in 35..55)
            assertTrue(scene.peak(early, 0) > 200)
            // The first few columns of the second glyph can already be fully lit.
            // Check for a feather across its ink, not a hard cut or a uniform tint.
            val box = scene.layout.getBoundingBox(1)
            val steps = (box.left.toInt() until box.right.toInt()).count { x ->
                (0 until box.bottom.toInt()).maxOf { y -> early[y * scene.width + x] ushr 24 } in 65..225
            }
            assertTrue(steps >= 5, "Missing gradient in $token")
            assertTrue(scene.peak(early, token.lastIndex) in 35..55)
            for (index in token.indices) assertTrue(scene.peak(wrap, index) >= 35, "$token disappeared at $index")
            assertTrue(scene.peak(end, token.lastIndex) > 200)
            assertContentEquals(early, scene.frame(440))
        }
    }

    @Test
    fun japaneseVoicingMarksDoNotGetTheirOwnBeat() {
        assertContentEquals(intArrayOf(0, 2, 4, 6, 8), graphemeBoundaries("か\u3099は\u309Aｶ\uFF9Eﾊ\uFF9F"))
    }

    @Test
    fun heldNotesKeepTheirGlyphsOnRightAlignedAndNarrowLines() {
        val scene = Scene("[00:00]<00:00>Stay <00:02>here<00:03>", 240, TextAlign.Right)
        val held = scene.frame(1260)
        assertTrue(scene.peak(held, 0) > 200)
        assertTrue(scene.peak(held, 2) in 70..230)
        assertTrue(scene.peak(held, 8) in 35..55)
        val narrow = Scene("[00:00]<00:00>MMMMMM<00:02>", 72)
        val wrapped = narrow.frame(1460)
        for (index in 0..5) assertTrue(narrow.peak(wrapped, index) >= 35)
    }
}
