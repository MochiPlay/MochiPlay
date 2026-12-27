package dev.mochiplay.app

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.FileSystem
import org.jetbrains.skia.Image

internal actual suspend fun decodeCover(path: String, allowNetwork: Boolean): ImageBitmap? = withContext(Dispatchers.Default) {
    try {
        val file = CoverCache.resolve(path, allowNetwork) ?: return@withContext null
        Image.makeFromEncoded(FileSystem.SYSTEM.read(file) { readByteArray() }).toComposeImageBitmap()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}
