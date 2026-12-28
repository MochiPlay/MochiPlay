package dev.mochiplay.nativeui

import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.skiaCanvas
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Surface
import ui.feice.mochi.effect.glass.GlassScroll
import ui.feice.mochi.utils.OffscreenSurfaces

// Borrow the renderer's context, which survives framebuffer replacement on resize.
// The single SDL window owns it; don't create a second GL context or close this one.
@Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
fun bindWindowGlass(canvas: Canvas) {
    if (OffscreenSurfaces.gpu != null) return
    val gpu = (canvas.skiaCanvas._owner as? Surface)?._context ?: return
    OffscreenSurfaces.gpu = { width, height ->
        try {
            Surface.makeRenderTarget(gpu, true, ImageInfo.makeN32Premul(width, height))
        } catch (_: IllegalArgumentException) {
            // Unsupported target size: let Mochi use its normal raster surface.
            null
        }
    }
}

fun unbindWindowGlass() {
    OffscreenSurfaces.gpu = null
}

// Share the motion counter so ending a resize cannot cancel concurrent scrolling.
fun setWindowResizing(active: Boolean) {
    if (active) GlassScroll.begin() else GlassScroll.end()
}
