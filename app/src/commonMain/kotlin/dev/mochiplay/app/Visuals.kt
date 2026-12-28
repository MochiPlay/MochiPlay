package dev.mochiplay.app

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import ui.feice.mochi.theme.LocalContentColor
import ui.feice.mochi.theme.MochiTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ui.feice.mochi.icons.MochiIconStyle
import ui.feice.mochi.icons.MochiIonicon

@Composable
fun Glyph(name: String, modifier: Modifier = Modifier, size: Dp = 22.dp,
          tint: Color = LocalContentColor.current, filled: Boolean = true) {
    MochiIonicon(name, modifier, if (filled) MochiIconStyle.Filled else MochiIconStyle.Outline, tint, size)
}

internal val LocalCoverNetwork = compositionLocalOf { true }
internal expect suspend fun decodeCover(path: String, allowNetwork: Boolean): ImageBitmap?
private val coverCache = linkedMapOf<String, ImageBitmap>()
private var pixels = 0L

@Composable
fun rememberCoverBitmap(path: String?): ImageBitmap? {
    var bitmap by remember(path) { mutableStateOf(path?.let { coverCache[it] }) }
    val allowNetwork = LocalCoverNetwork.current
    LaunchedEffect(path, allowNetwork) {
        if (!path.isNullOrBlank() && bitmap == null) {
            val decoded = decodeCover(path, allowNetwork) ?: return@LaunchedEffect
            if (path !in coverCache) {
                coverCache[path] = decoded
                pixels += decoded.width.toLong() * decoded.height
                while (pixels > 12_000_000 && coverCache.size > 1) {
                    val oldest = coverCache.remove(coverCache.keys.first()) ?: break
                    pixels -= oldest.width.toLong() * oldest.height
                }
            }
            bitmap = coverCache[path]
        }
    }
    return bitmap
}

@Composable
fun Art(path: String?, modifier: Modifier = Modifier, radius: Dp = 8.dp) {
    ArtBitmap(rememberCoverBitmap(path), modifier, radius)
}

@Composable
internal fun ArtBitmap(image: ImageBitmap?, modifier: Modifier, radius: Dp) {
    val shape = RoundedCornerShape(radius)
    if (image == null) Box(modifier.clip(shape).background(MochiTheme.colorScheme.surfaceVariant),contentAlignment = Alignment.Center) {
        Glyph("musical-notes", tint = MochiTheme.colorScheme.onSurfaceVariant.copy(.45f))
    } else Image(image, null, modifier.clip(shape), contentScale = ContentScale.Crop)
}
