package dev.mochiplay.app.player

import kotlin.math.pow

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** Harmonized dynamic palette powering Now Playing, Lyrics, and Queue backgrounds. */
@Immutable
data class PlayerThemePalette(
    val topColor: Color,
    val midColor: Color,
    val bottomColor: Color,
    val accentColor: Color,
    val orbA: Color,
    val orbB: Color,
    val onBackground: Color = Color.White,
    val onBackgroundMuted: Color = Color.White.copy(alpha = 0.74f),
    val onBackgroundSubtle: Color = Color.White.copy(alpha = 0.58f),
    val controlTrack: Color = Color.White.copy(alpha = 0.22f),
    val controlBuffered: Color = Color.White.copy(alpha = 0.34f),
    val controlActive: Color = Color.White.copy(alpha = 0.88f),
    val pillUnselectedSurface: Color = Color.White.copy(alpha = 0.14f),
    val pillSelectedSurface: Color = Color.White.copy(alpha = 0.68f),
    val pillSelectedContent: Color
)

private val FallbackPalettes = listOf(
    Triple(Color(0xFF5A2510), Color(0xFF3E190C), Color(0xFF28100A)), // Warm mahogany (square.png vibe)
    Triple(Color(0xFF1F3853), Color(0xFF253445), Color(0xFF161E29)), // Midnight slate (immersive/queue vibe)
    Triple(Color(0xFF591B22), Color(0xFF3D262D), Color(0xFF262D38)), // Crimson-slate (lyrics.png vibe)
    Triple(Color(0xFF223D36), Color(0xFF172C2A), Color(0xFF0E1B1C)), // Deep pine
    Triple(Color(0xFF3A244F), Color(0xFF281B38), Color(0xFF171223)), // Velvet plum
    Triple(Color(0xFF4F3418), Color(0xFF332215), Color(0xFF1D1510)), // Amber umber
)

/**
 * Pure Kotlin CMP palette extraction from ImageBitmap (works identically on Android & Desktop Skia).
 * Safely catches hardware-backed bitmap exceptions and enforces WCAG contrast ceilings for white text.
 */
fun extractPlayerPalette(
    seedKey: String,
    seedColor: Color? = null,
    bitmap: ImageBitmap? = null,
    highContrast: Boolean = false
): PlayerThemePalette {
    if (highContrast) {
        return PlayerThemePalette(
            topColor = Color(0xFF0E0E10),
            midColor = Color(0xFF0E0E10),
            bottomColor = Color(0xFF0E0E10),
            accentColor = Color(0xFFFFFFFF),
            orbA = Color(0xFF0E0E10),
            orbB = Color(0xFF0E0E10),
            onBackgroundMuted = Color.White.copy(alpha = 0.82f),
            onBackgroundSubtle = Color.White.copy(alpha = 0.68f),
            controlTrack = Color.White.copy(alpha = 0.30f),
            controlActive = Color.White,
            pillUnselectedSurface = Color.White.copy(alpha = 0.18f),
            pillSelectedSurface = Color.White,
            pillSelectedContent = Color(0xFF0E0E10)
        )
    }

    val sampled = bitmap?.let(::sampleDominantSwatches)
    val baseTop: Color
    val baseMid: Color
    val baseBottom: Color
    val accent: Color

    when {
        sampled != null -> {
            baseTop = deepenForWhiteText(sampled.first, maxLum = 0.13f, minSat = 0.24f)
            baseMid = deepenForWhiteText(sampled.second, maxLum = 0.085f, minSat = 0.20f)
            baseBottom = deepenForWhiteText(sampled.third, maxLum = 0.048f, minSat = 0.16f)
            accent = boostAccent(sampled.first)
        }
        seedColor != null -> {
            baseTop = deepenForWhiteText(seedColor, maxLum = 0.14f, minSat = 0.28f)
            baseMid = deepenForWhiteText(blendColors(seedColor, Color(0xFF141820), 0.42f), maxLum = 0.085f, minSat = 0.20f)
            baseBottom = deepenForWhiteText(blendColors(seedColor, Color(0xFF0D1016), 0.68f), maxLum = 0.048f, minSat = 0.16f)
            accent = boostAccent(seedColor)
        }
        else -> {
            val idx = abs(seedKey.hashCode()) % FallbackPalettes.size
            val triple = FallbackPalettes[idx]
            baseTop = triple.first
            baseMid = triple.second
            baseBottom = triple.third
            accent = boostAccent(triple.first)
        }
    }

    return PlayerThemePalette(
        topColor = baseTop,
        midColor = baseMid,
        bottomColor = baseBottom,
        accentColor = accent,
        orbA = shiftLightness(baseTop, 0.10f),
        orbB = shiftLightness(baseMid, 0.08f),
        pillSelectedContent = darken(baseBottom, 0.45f)
    )
}

private fun sampleDominantSwatches(bitmap: ImageBitmap): Triple<Color, Color, Color>? {
    return try {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return null
        val stepX = (w / 10).coerceAtLeast(1)
        val stepY = (h / 10).coerceAtLeast(1)
        val samplesW = ((w - 1) / stepX) + 1
        val samplesH = ((h - 1) / stepY) + 1
        val buffer = IntArray(w * h)
        // Guard extremely huge bitmaps from unnecessary copies
        if (w * h > 1024 * 1024) {
            // Sample top/mid/bottom strips cleanly
            val topBuf = IntArray(w)
            val midBuf = IntArray(w)
            val botBuf = IntArray(w)
            bitmap.readPixels(topBuf, startX = 0, startY = (h * 0.2f).toInt().coerceIn(0, h - 1), width = w, height = 1)
            bitmap.readPixels(midBuf, startX = 0, startY = (h * 0.55f).toInt().coerceIn(0, h - 1), width = w, height = 1)
            bitmap.readPixels(botBuf, startX = 0, startY = (h * 0.85f).toInt().coerceIn(0, h - 1), width = w, height = 1)
            val c1 = averageRichColor(topBuf, step = (w / 24).coerceAtLeast(1))
            val c2 = averageRichColor(midBuf, step = (w / 24).coerceAtLeast(1))
            val c3 = averageRichColor(botBuf, step = (w / 24).coerceAtLeast(1))
            return Triple(c1, c2, c3)
        }
        bitmap.readPixels(buffer)
        var rTop = 0f; var gTop = 0f; var bTop = 0f; var wTop = 0f
        var rMid = 0f; var gMid = 0f; var bMid = 0f; var wMid = 0f
        var rBot = 0f; var gBot = 0f; var bBot = 0f; var wBot = 0f
        for (sy in 0 until samplesH) {
            val y = (sy * stepY).coerceAtMost(h - 1)
            val yFrac = y.toFloat() / h
            for (sx in 0 until samplesW) {
                val x = (sx * stepX).coerceAtMost(w - 1)
                val argb = buffer[y * w + x]
                val a = ((argb ushr 24) and 0xFF) / 255f
                if (a < 0.5f) continue
                val r = ((argb ushr 16) and 0xFF) / 255f
                val g = ((argb ushr 8) and 0xFF) / 255f
                val b = (argb and 0xFF) / 255f
                val maxC = maxOf(r, g, b)
                val minC = minOf(r, g, b)
                val sat = if (maxC > 0f) (maxC - minC) / maxC else 0f
                val weight = 0.25f + sat * 1.8f
                when {
                    yFrac < 0.42f -> { rTop += r * weight; gTop += g * weight; bTop += b * weight; wTop += weight }
                    yFrac < 0.76f -> { rMid += r * weight; gMid += g * weight; bMid += b * weight; wMid += weight }
                    else -> { rBot += r * weight; gBot += g * weight; bBot += b * weight; wBot += weight }
                }
            }
        }
        if (wTop == 0f || wMid == 0f || wBot == 0f) return null
        Triple(
            Color(rTop / wTop, gTop / wTop, bTop / wTop),
            Color(rMid / wMid, gMid / wMid, bMid / wMid),
            Color(rBot / wBot, gBot / wBot, bBot / wBot)
        )
    } catch (_: Throwable) {
        null
    }
}

private fun averageRichColor(row: IntArray, step: Int): Color {
    var rs = 0f; var gs = 0f; var bs = 0f; var ws = 0f
    var i = 0
    while (i < row.size) {
        val argb = row[i]
        val r = ((argb ushr 16) and 0xFF) / 255f
        val g = ((argb ushr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        val maxC = maxOf(r, g, b)
        val minC = minOf(r, g, b)
        val sat = if (maxC > 0f) (maxC - minC) / maxC else 0f
        val w = 0.3f + sat * 1.5f
        rs += r * w; gs += g * w; bs += b * w; ws += w
        i += step
    }
    return if (ws > 0f) Color(rs / ws, gs / ws, bs / ws) else Color(0xFF282E3A)
}

private fun deepenForWhiteText(color: Color, maxLum: Float, minSat: Float): Color {
    val hsl = colorToHsl(color)
    val s = hsl[1].coerceAtLeast(if (hsl[1] > 0.04f) minSat else hsl[1]).coerceAtMost(0.72f)
    var l = hsl[2].coerceIn(0.10f, 0.34f)
    var candidate = hslToColor(hsl[0], s, l)
    var guard = 0
    while (candidate.luminance() > maxLum && guard < 12) {
        l *= 0.84f
        candidate = hslToColor(hsl[0], s, l)
        guard++
    }
    return candidate
}

private fun boostAccent(color: Color): Color {
    val hsl = colorToHsl(color)
    return hslToColor(hsl[0], hsl[1].coerceIn(0.35f, 0.82f), hsl[2].coerceIn(0.55f, 0.72f))
}

private fun shiftLightness(color: Color, delta: Float): Color {
    val hsl = colorToHsl(color)
    return hslToColor(hsl[0], (hsl[1] * 1.08f).coerceAtMost(0.85f), (hsl[2] + delta).coerceIn(0.05f, 0.65f))
}

private fun darken(color: Color, factor: Float): Color = Color(
    red = (color.red * (1f - factor)).coerceIn(0f, 1f),
    green = (color.green * (1f - factor)).coerceIn(0f, 1f),
    blue = (color.blue * (1f - factor)).coerceIn(0f, 1f),
    alpha = 1f
)

private fun blendColors(a: Color, b: Color, t: Float): Color = Color(
    red = a.red + (b.red - a.red) * t,
    green = a.green + (b.green - a.green) * t,
    blue = a.blue + (b.blue - a.blue) * t,
    alpha = 1f
)

private fun colorToHsl(color: Color): FloatArray {
    val r = color.red; val g = color.green; val b = color.blue
    val max = maxOf(r, g, b)
    val min = minOf(r, g, b)
    val l = (max + min) / 2f
    val d = max - min
    if (d == 0f) return floatArrayOf(0f, 0f, l)
    val s = if (l > 0.5f) d / (2f - max - min) else d / (max + min)
    val h = when (max) {
        r -> ((g - b) / d + if (g < b) 6f else 0f) / 6f
        g -> ((b - r) / d + 2f) / 6f
        else -> ((r - g) / d + 4f) / 6f
    }
    return floatArrayOf(h, s, l)
}

private fun hslToColor(h: Float, s: Float, l: Float): Color {
    if (s == 0f) return Color(l, l, l)
    val q = if (l < 0.5f) l * (1f + s) else l + s - l * s
    val p = 2f * l - q
    fun hue2rgb(tIn: Float): Float {
        var t = tIn
        if (t < 0f) t += 1f
        if (t > 1f) t -= 1f
        return when {
            t < 1f / 6f -> p + (q - p) * 6f * t
            t < 1f / 2f -> q
            t < 2f / 3f -> p + (q - p) * (2f / 3f - t) * 6f
            else -> p
        }
    }
    return Color(hue2rgb(h + 1f / 3f), hue2rgb(h), hue2rgb(h - 1f / 3f), 1f)
}

/**
 * Album color scheme mirroring Apple Music 7.1.0 Android (`Lor3.c` / `Lxa1$a.b` / `Lli3$a.c`).
 * Respects both dark and light album artwork instead of forcing white-on-dark everywhere.
 */
@Immutable
data class AlbumColorScheme(
    val isDark: Boolean,
    val rawBg: Color,
    val topColor: Color,
    val midColor: Color,
    val bottomColor: Color,
    val onBackground: Color,
    val onMuted: Color,
    val onSubtle: Color,
    val divider: Color,
    val glassContainer: Color,
    val actionSurface: Color,
    val playContainer: Color,
    val playContent: Color,
    val overlayScrim: Color,
    val isResolved: Boolean = true,
)

private val albumRawColorCache = linkedMapOf<String, Color>()

private fun cacheAlbumRawColor(key: String, color: Color) {
    if (key.isBlank()) return
    albumRawColorCache.remove(key)
    albumRawColorCache[key] = color
    while (albumRawColorCache.size > 128) {
        val oldest = albumRawColorCache.keys.firstOrNull() ?: break
        albumRawColorCache.remove(oldest)
    }
}

/**
 * Apple Music 7.1.0 `Lor3.c` luminance formula (linearized sRGB with P3-derived weights).
 */
internal fun appleLuminance(color: Color): Float {
    fun linearize(channel: Float): Float =
        if (channel <= 0.04045f) channel / 12.92f
        else ((channel + 0.055f) / 1.055f).toDouble().pow(2.4).toFloat()
    return 0.222495f * linearize(color.red) +
        0.716895f * linearize(color.green) +
        0.0606098f * linearize(color.blue)
}

private fun parseHexColorOrNull(hex: String): Color? {
    val clean = hex.trim().removePrefix("#")
    if (clean.length != 6 && clean.length != 8) return null
    val parsed = clean.toLongOrNull(16) ?: return null
    val argb = if (clean.length == 6) (0xFF000000L or parsed) else parsed
    return Color(argb.toInt())
}

/**
 * Exact adaptation of Apple Music 7.1.0 `Lli3$a.c` + `Lxa1$a.b`:
 * - Prefers server-provided `artwork.bgColor` hex; falls back to dominant cover swatch.
 * - Uses luminance threshold `0.43f` (`0x3edc28f6`) for `isDark`.
 * - Dark artwork uses tone-mapped HSL (`s > 0.13`, `h/(1+0.11h)`, `s/(1+0.9s)`, `l >= 0.18`,
 *   darken toward black by `lum * 0.25` if `lum > 0.15`).
 * - Light artwork keeps a clean light tinted surface with dark charcoal foregrounds so status bar
 *   icons (dark) and floating liquid glass buttons match the actual cover tone.
 */
fun extractAppleAlbumColorScheme(
    seedKey: String,
    bgColorHex: String = "",
    bitmap: ImageBitmap? = null,
    highContrast: Boolean = false,
    cacheKey: String = seedKey,
    fallbackBg: Color? = null,
): AlbumColorScheme {
    if (highContrast) {
        return AlbumColorScheme(
            isDark = true,
            rawBg = Color(0xFF0E0E10),
            topColor = Color(0xFF0E0E10),
            midColor = Color(0xFF0E0E10),
            bottomColor = Color(0xFF0E0E10),
            onBackground = Color.White,
            onMuted = Color.White.copy(alpha = 0.82f),
            onSubtle = Color.White.copy(alpha = 0.68f),
            divider = Color.White.copy(alpha = 0.24f),
            glassContainer = Color(0xCC1E1E22),
            actionSurface = Color.White.copy(alpha = 0.18f),
            playContainer = Color.White,
            playContent = Color(0xFF0E0E10),
            overlayScrim = Color.White.copy(alpha = 0.08f),
            isResolved = true,
        )
    }

    val hexColor = parseHexColorOrNull(bgColorHex)
    val sampledColor = if (hexColor == null) bitmap?.let(::sampleDominantSwatches)?.first else null
    val freshReal = hexColor ?: sampledColor
    if (freshReal != null) cacheAlbumRawColor(cacheKey, freshReal)
    val cachedReal = if (freshReal == null) albumRawColorCache[cacheKey] else null
    val isResolved = freshReal != null || cachedReal != null
    // Never flash a random hash-derived palette while the real cover bitmap or metadata hex is still loading.
    val raw = freshReal
        ?: cachedReal
        ?: fallbackBg
        ?: FallbackPalettes[abs(seedKey.hashCode()) % FallbackPalettes.size].first

    val rawLum = appleLuminance(raw)
    val isDark = rawLum < 0.43f

    val topBg: Color
    val midBg: Color
    val bottomBg: Color
    if (isDark) {
        val hsl = colorToHsl(raw)
        var h = hsl[0]
        var s = hsl[1]
        var l = hsl[2]
        if (s > 0.13f) {
            h /= (1f + 0.11f * h)
            s /= (1f + 0.9f * s)
        }
        if (l < 0.18f) l = 0.18f
        var adjusted = hslToColor(h, s.coerceIn(0f, 1f), l.coerceIn(0f, 1f))
        val adjLum = appleLuminance(adjusted)
        if (adjLum > 0.15f) {
            adjusted = blendColors(adjusted, Color.Black, (adjLum * 0.25f).coerceIn(0f, 0.55f))
        }
        topBg = adjusted
        midBg = blendColors(adjusted, Color(0xFF141418), 0.34f)
        bottomBg = blendColors(adjusted, Color(0xFF0B0B0D), 0.72f)
    } else {
        // Light artwork (e.g. white/cream/pastel covers): preserve Apple Music's clean bright header
        // and fade smoothly into an off-white background with crisp dark typography & dark status bar.
        val lightTop = blendColors(raw, Color.White, 0.18f)
        topBg = lightTop
        midBg = blendColors(lightTop, Color(0xFFF6F6F8), 0.58f)
        bottomBg = Color(0xFFF6F6F8)
    }

    // Re-verify actual rendered top background luminance so status bar & glass buttons NEVER disagree.
    val effectiveDark = appleLuminance(topBg) < 0.43f
    val onBg = if (effectiveDark) Color.White else Color(0xFF141416)
    val onMuted = onBg.copy(alpha = if (effectiveDark) 0.72f else 0.64f)
    val onSubtle = onBg.copy(alpha = if (effectiveDark) 0.54f else 0.48f)
    val divider = onBg.copy(alpha = if (effectiveDark) 0.14f else 0.12f)
    val glassContainer = if (effectiveDark) {
        Color.White.copy(alpha = 0.16f)
    } else {
        Color.Black.copy(alpha = 0.08f)
    }
    val actionSurface = if (effectiveDark) {
        Color.White.copy(alpha = 0.16f)
    } else {
        Color.Black.copy(alpha = 0.07f)
    }
    val playContainer = if (effectiveDark) Color.White else Color(0xFF141416)
    val playContent = if (effectiveDark) Color(0xFF141416) else Color.White
    val scrimBase = if (effectiveDark) Color.White else Color.Black
    val rawScrimAlpha = (0.02f + (appleLuminance(raw).coerceIn(0f, 1f) * 0.07f)).coerceIn(0.02f, 0.09f)
    val scrimAlpha = if (effectiveDark) rawScrimAlpha else (rawScrimAlpha - 0.07f).coerceAtLeast(0f)

    return AlbumColorScheme(
        isDark = effectiveDark,
        rawBg = raw,
        topColor = topBg,
        midColor = midBg,
        bottomColor = bottomBg,
        onBackground = onBg,
        onMuted = onMuted,
        onSubtle = onSubtle,
        divider = divider,
        glassContainer = glassContainer,
        actionSurface = actionSurface,
        playContainer = playContainer,
        playContent = playContent,
        overlayScrim = scrimBase.copy(alpha = scrimAlpha),
        isResolved = isResolved,
    )
}

/**
 * Animated cover-derived gradient backdrop with soft ambient color orbs.
 * Automatically degrades to a flat accessible surface when reduceMotion or highContrast is true.
 */
@Composable
fun PlayerDynamicBackground(
    palette: PlayerThemePalette,
    modifier: Modifier = Modifier,
    animateOrbs: Boolean = true,
    highContrast: Boolean = false,
    content: @Composable () -> Unit
) {
    val top by animateColorAsState(palette.topColor, tween(520))
    val mid by animateColorAsState(palette.midColor, tween(520))
    val bot by animateColorAsState(palette.bottomColor, tween(520))

    Box(modifier = modifier.fillMaxSize().drawWithCache {
        val gradient = Brush.verticalGradient(0f to top, 0.48f to mid, 1f to bot)
        onDrawBehind { drawRect(gradient) }
    }) {
        if (animateOrbs && !highContrast) {
            val orbA by animateColorAsState(palette.orbA, tween(680))
            val orbB by animateColorAsState(palette.orbB, tween(680))
            val infinite = rememberInfiniteTransition()
            val phase by infinite.animateFloat(
                initialValue = 0f,
                targetValue = (2.0 * PI).toFloat(),
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 18_000, easing = LinearEasing),
                    repeatMode = RepeatMode.Restart
                )
            )
            // Keep gradients in local coordinates. Only their translation changes during the 18 s loop.
            Spacer(Modifier.fillMaxSize().graphicsLayer().drawWithCache {
                val w = size.width
                val h = size.height
                val r1 = maxOf(w, h) * 0.62f
                val r2 = maxOf(w, h) * 0.54f
                val first = Brush.radialGradient(
                    listOf(orbA.copy(alpha = 0.34f), Color.Transparent), center = Offset.Zero, radius = r1
                )
                val second = Brush.radialGradient(
                    listOf(orbB.copy(alpha = 0.28f), Color.Transparent), center = Offset.Zero, radius = r2
                )
                onDrawBehind {
                    val angle = phase
                    val x = cos(angle)
                    val y = sin(angle)
                    translate(w * (0.28f + 0.16f * x), h * (0.24f + 0.10f * y)) {
                        drawCircle(first, radius = r1, center = Offset.Zero)
                    }
                    translate(w * (0.76f - 0.18f * y), h * (0.64f + 0.12f * x)) {
                        drawCircle(second, radius = r2, center = Offset.Zero)
                    }
                }
            })
        }
        content()
    }
}

@Composable
fun rememberPlayerPalette(
    seedKey: String,
    seedColor: Color?,
    bitmap: ImageBitmap?,
    highContrast: Boolean
): PlayerThemePalette = remember(seedKey, seedColor, bitmap, highContrast) {
    extractPlayerPalette(seedKey = seedKey, seedColor = seedColor, bitmap = bitmap, highContrast = highContrast)
}
