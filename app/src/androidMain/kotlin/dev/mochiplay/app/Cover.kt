package dev.mochiplay.app

import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal actual suspend fun decodeCover(path: String, allowNetwork: Boolean): ImageBitmap? = withContext(Dispatchers.IO) {
    try {
        val file = CoverCache.resolve(path, allowNetwork)?.toString() ?: return@withContext null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file, bounds)
        val options = BitmapFactory.Options().apply {
            while (maxOf(bounds.outHeight, bounds.outWidth) / inSampleSize.coerceAtLeast(1) > 1600) {
                inSampleSize = inSampleSize.coerceAtLeast(1) * 2
            }
        }
        BitmapFactory.decodeFile(file, options)?.asImageBitmap()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}
