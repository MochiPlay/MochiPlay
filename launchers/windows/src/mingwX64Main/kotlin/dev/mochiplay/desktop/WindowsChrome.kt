@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package dev.mochiplay.desktop

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowState
import dev.mochiplay.app.WindowChrome
import dev.mochiplay.app.WindowControls
import dev.mochiplay.app.WindowControlsWidth
import dev.mochiplay.nativeui.setWindowResizing
import kotlinx.cinterop.*
import platform.windows.*
import sdl3.*
import kotlin.math.roundToInt

private const val CHROME_ID = 0x4d43uL

// DWMWA_SYSTEMBACKDROP_TYPE = 38, DWMSBT_TRANSIENTWINDOW = 3 (Desktop Acrylic).
// Older Windows versions retain the opaque theme when DWM declines the attribute.
private fun enableDesktopAcrylic(hwnd: HWND): Boolean = memScoped {
    val dwm = GetModuleHandleW("dwmapi.dll") ?: return@memScoped false
    val setAttribute = GetProcAddress(dwm, "DwmSetWindowAttribute")
        ?.reinterpret<CFunction<(HWND?, UInt, COpaquePointer?, UInt) -> Int>>() ?: return@memScoped false
    fun set(attribute: UInt, value: Int): Boolean {
        val data = alloc<IntVar>().apply { this.value = value }
        return setAttribute(hwnd, attribute, data.ptr, sizeOf<IntVar>().toUInt()) == 0
    }
    if (!set(38u, 3)) return@memScoped false
    // Let DWM antialias the edge of the same surface that supplies acrylic.
    // DWMWA_BORDER_COLOR = DWMWA_COLOR_NONE, DWMWA_WINDOW_CORNER_PREFERENCE = DWMWCP_ROUND.
    set(34u, -2)
    set(33u, 2)
    true
}

// A caption participates in Compose's normal z-order, clipping and pointer hit testing.
// Windows handles the drag itself; the marker never consumes a Compose gesture.
internal class CaptionNode : Modifier.Node(), PointerInputModifierNode {
    override fun onPointerEvent(pointerEvent: PointerEvent, pass: PointerEventPass, bounds: IntSize) = Unit
    override fun onCancelPointerInput() = Unit
}

private data object Caption : ModifierNodeElement<CaptionNode>() {
    override fun create() = CaptionNode()
    override fun update(node: CaptionNode) = Unit
}

internal class WindowsChrome(
    private val state: WindowState,
    private val close: () -> Unit,
    private val bindMediaWindow: (Long) -> () -> Unit,
) : WindowChrome {
    override val controlsInset = WindowControlsWidth
    private val dragAreas = mutableMapOf<Any, Rect>()

    @Composable
    override fun DragArea(modifier: Modifier) {
        val key = remember(this) { Any() }
        DisposableEffect(this) { onDispose { dragAreas.remove(key) } }
        androidx.compose.foundation.layout.Spacer(modifier.onGloballyPositioned {
            dragAreas[key] = it.boundsInRoot()
        }.then(Caption))
    }

    var isCaption: ((Offset) -> Boolean)? = null
    private var density = 1f
    private var handle: HWND? = null
    private var ref: StableRef<WindowsChrome>? = null

    override var hasFrostedBackdrop by mutableStateOf(false)
        private set
    @Composable
    override fun Controls(modifier: Modifier) {
        val scale = LocalDensity.current.density
        val window = remember(this) {
            memScoped {
                val count = alloc<IntVar>()
                val windows = checkNotNull(SDL_GetWindows(count.ptr))
                try {
                    check(count.value == 1)
                    checkNotNull(windows[0])
                } finally { SDL_free(windows) }
            }
        }
        DisposableEffect(this) {
            val properties = SDL_GetWindowProperties(window)
            val hwnd = checkNotNull(SDL_GetPointerProperty(properties, SDL_PROP_WINDOW_WIN32_HWND_POINTER, null))
            attach(hwnd.reinterpret())
            val unbindMedia = bindMediaWindow(hwnd.toLong())
            onDispose {
                unbindMedia()
                detach()
            }
        }
        SideEffect {
            if (density != scale) {
                density = scale
                handle?.let(::shape)
            }
        }
        WindowControls(
            maximized = state.placement == WindowPlacement.Maximized,
            onMinimize = { state.isMinimized = true },
            onToggleMaximize = ::toggle,
            onClose = close,
            modifier = modifier,
        )
    }

    private fun toggle() {
        state.placement = if (state.placement == WindowPlacement.Maximized) WindowPlacement.Floating else WindowPlacement.Maximized
    }

    private fun attach(hwnd: HWND) {
        val owner = StableRef.create(this@WindowsChrome)
        if (SetWindowSubclass(hwnd, chromeProc, CHROME_ID, owner.asCPointer().toLong().toULong()) == 0) {
            owner.dispose()
            error("Cannot attach MochiPlay window controls")
        }
        handle = hwnd
        ref = owner
        hasFrostedBackdrop = enableDesktopAcrylic(hwnd)
        shape(hwnd)
    }

    var renderResizeFrame: (() -> Unit)? = null
    private var resizing = false
    private var drawing = false

    fun beginResize(hwnd: HWND) {
        if (resizing) return
        resizing = true
        setWindowResizing(true)
        // A fixed region clips a growing window; rebuilding it for every pixel forces extra paints.
        if (!hasFrostedBackdrop) {
            lastDiameter = -1
            SetWindowRgn(hwnd, null, 0)
        }
    }

    fun resized(hwnd: HWND) {
        if (!resizing) return shape(hwnd)
        if (drawing || IsIconic(hwnd) != 0) return
        drawing = true
        try {
            renderResizeFrame?.invoke()
        } finally {
            drawing = false
        }
    }

    fun endResize(hwnd: HWND) {
        if (!resizing) return
        resizing = false
        setWindowResizing(false)
        shape(hwnd)
    }

    fun detach() {
        val hwnd = handle ?: return
        RemoveWindowSubclass(hwnd, chromeProc, CHROME_ID)
        if (resizing) setWindowResizing(false)
        resizing = false
        handle = null
        ref?.dispose()
        ref = null
    }

    private var lastWidth = 0
    private var lastHeight = 0
    private var lastDiameter = -1

    fun shape(hwnd: HWND) = memScoped {
        if (hasFrostedBackdrop || IsIconic(hwnd) != 0) return@memScoped
        val rect = alloc<RECT>()
        if (GetWindowRect(hwnd, rect.ptr) == 0) return@memScoped
        val width = rect.right - rect.left
        val height = rect.bottom - rect.top
        val diameter = if (IsZoomed(hwnd) != 0) 0 else (36 * density).roundToInt()
        // SetWindowRgn itself can trigger another window-position notification.
        if (width == lastWidth && height == lastHeight && diameter == lastDiameter) return@memScoped
        lastWidth = width
        lastHeight = height
        lastDiameter = diameter
        if (diameter == 0) {
            SetWindowRgn(hwnd, null, 1)
            return@memScoped
        }
        val region = CreateRoundRectRgn(0, 0, width + 1, height + 1, diameter, diameter)
            ?: return@memScoped
        // Win32 takes ownership of the region on success.
        if (SetWindowRgn(hwnd, region, 1) == 0) DeleteObject(region)
    }

    fun hit(hwnd: HWND, coords: LPARAM): Int = memScoped {
        val point = alloc<POINT>()
        point.x = coords.toShort().toInt()
        point.y = (coords shr 16).toShort().toInt()
        ScreenToClient(hwnd, point.ptr)
        val x = point.x
        val y = point.y
        if (IsZoomed(hwnd) == 0) {
            val rect = alloc<RECT>()
            GetClientRect(hwnd, rect.ptr)
            val edge = (5 * density).roundToInt()
            val corner = edge * 3
            val right = rect.right - x
            val bottom = rect.bottom - y
            when {
                x < corner && y < corner -> return@memScoped HTTOPLEFT
                right <= corner && y < corner -> return@memScoped HTTOPRIGHT
                x < corner && bottom <= corner -> return@memScoped HTBOTTOMLEFT
                right <= corner && bottom <= corner -> return@memScoped HTBOTTOMRIGHT
                x < edge -> return@memScoped HTLEFT
                right <= edge -> return@memScoped HTRIGHT
                y < edge -> return@memScoped HTTOP
                bottom <= edge -> return@memScoped HTBOTTOM
            }
        }
        val pos = Offset(x.toFloat(), y.toFloat())
        // Bounds are only a fast rejection for the rest of the window, never proof of a hit.
        if (dragAreas.values.any { it.contains(pos) } && isCaption?.invoke(pos) == true) HTCAPTION else HTCLIENT
    }

    fun sizeLimits(hwnd: HWND, info: MINMAXINFO) = memScoped {
        info.ptMinTrackSize.x = (480 * density).roundToInt()
        info.ptMinTrackSize.y = (380 * density).roundToInt()
        val monitor = MonitorFromWindow(hwnd, MONITOR_DEFAULTTONEAREST.toUInt())
        val bounds = alloc<MONITORINFO>()
        bounds.cbSize = sizeOf<MONITORINFO>().toUInt()
        if (GetMonitorInfoW(monitor, bounds.ptr) != 0) {
            val work = bounds.rcWork
            info.ptMaxPosition.x = work.left - bounds.rcMonitor.left
            info.ptMaxPosition.y = work.top - bounds.rcMonitor.top
            info.ptMaxSize.x = work.right - work.left
            info.ptMaxSize.y = work.bottom - work.top
        }
    }
}

private val chromeProc: SUBCLASSPROC = staticCFunction { hwnd: HWND?, message: UInt, w: ULong, l: Long, _: ULong, data: ULong ->
    val window = hwnd ?: return@staticCFunction 0L
    val chrome = data.toLong().toCPointer<ByteVar>()!!.asStableRef<WindowsChrome>().get()
    when (message.toInt()) {
        WM_NCHITTEST -> return@staticCFunction chrome.hit(window, l).toLong()
        WM_GETMINMAXINFO -> {
            DefSubclassProc(window, message, w, l)
            chrome.sizeLimits(window, l.toCPointer<MINMAXINFO>()!!.pointed)
            return@staticCFunction 0L
        }
        WM_SIZING -> chrome.beginResize(window)
        WM_SIZE -> {
            // SDL must publish the new pixel size before Compose measures the frame.
            val result = DefSubclassProc(window, message, w, l)
            chrome.resized(window)
            return@staticCFunction result
        }
        WM_EXITSIZEMOVE -> chrome.endResize(window)
        WM_NCDESTROY -> chrome.detach()
    }
    DefSubclassProc(window, message, w, l)
}
