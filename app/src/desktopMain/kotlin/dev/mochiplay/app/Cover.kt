package dev.mochiplay.app

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image

internal actual suspend fun decodeCover(path: String, allowNetwork: Boolean): ImageBitmap? = withContext(Dispatchers.IO) {
    runCatching {
        val file = CoverCache.resolve(path, allowNetwork) ?: return@withContext null
        Image.makeFromEncoded(file.readBytes()).toComposeImageBitmap()
    }.getOrNull()
}
