@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package dev.mochiplay.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowState
import dev.mochiplay.app.WindowChrome
import dev.mochiplay.i18n.*
import kotlinx.cinterop.*
import platform.windows.*
import sdl3.*
import ui.feice.mochi.basic.MochiBarGroup
import ui.feice.mochi.basic.MochiBarGroupItem
import ui.feice.mochi.theme.LocalContentColor
import ui.feice.mochi.theme.MochiTheme
import kotlin.math.roundToInt

private const val CHROME_ID = 0x4d43uL

internal class WindowsChrome(private val state: WindowState, private val close: () -> Unit) : WindowChrome {
    override val controlsInset = 136.dp
    override val dragAreas = mutableMapOf<Any, Rect>()
    private var buttons = Rect.Zero
    private var density = 1f
    private var handle: HWND? = null
    private var ref: StableRef<WindowsChrome>? = null

    @Composable
    override fun Controls(modifier: Modifier) {
        val scale = LocalDensity.current.density
        DisposableEffect(this) {
            attach()
            onDispose { detach() }
        }
        SideEffect {
            if (density != scale) {
                density = scale
                handle?.let(::shape)
            }
        }
        val maximized = state.placement == WindowPlacement.Maximized
        MochiBarGroup(modifier.onGloballyPositioned { buttons = it.boundsInRoot() }) {
            WindowButton(WindowAction.Minimize, text(Res.string.window_minimize)) { state.isMinimized = true }
            if (maximized) WindowButton(WindowAction.Restore, text(Res.string.window_restore), ::toggle)
            else WindowButton(WindowAction.Maximize, text(Res.string.window_maximize), ::toggle)
            WindowButton(WindowAction.Close, text(Res.string.window_close), close)
        }
    }

    private fun toggle() {
        state.placement = if (state.placement == WindowPlacement.Maximized) WindowPlacement.Floating else WindowPlacement.Maximized
    }

    private fun attach() = memScoped {
        // The launcher owns one SDL window. Get its HWND even when starting in the background.
        val count = alloc<IntVar>()
        val windows = checkNotNull(SDL_GetWindows(count.ptr))
        val hwnd: HWND = try {
            check(count.value == 1)
            val properties = SDL_GetWindowProperties(windows[0])
            checkNotNull(SDL_GetPointerProperty(properties, SDL_PROP_WINDOW_WIN32_HWND_POINTER, null)).reinterpret()
        } finally { SDL_free(windows) }
        val owner = StableRef.create(this@WindowsChrome)
        if (SetWindowSubclass(hwnd, chromeProc, CHROME_ID, owner.asCPointer().toLong().toULong()) == 0) {
            owner.dispose()
            error("Cannot attach MochiPlay window controls")
        }
        handle = hwnd
        ref = owner
        shape(hwnd)
    }

    fun detach() {
        val hwnd = handle ?: return
        RemoveWindowSubclass(hwnd, chromeProc, CHROME_ID)
        handle = null
        ref?.dispose()
        ref = null
    }

    private var lastWidth = 0
    private var lastHeight = 0
    private var lastDiameter = -1

    fun shape(hwnd: HWND) = memScoped {
        if (IsIconic(hwnd) != 0) return@memScoped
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
        if (!buttons.contains(pos) && dragAreas.values.any { it.contains(pos) }) HTCAPTION else HTCLIENT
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
        WM_SIZE -> chrome.shape(window)
        WM_NCDESTROY -> chrome.detach()
    }
    DefSubclassProc(window, message, w, l)
}

private enum class WindowAction { Minimize, Maximize, Restore, Close }

@Composable
private fun RowScope.WindowButton(action: WindowAction, label: String, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val destructive = action == WindowAction.Close && hovered
    val ink = if (destructive) MochiTheme.colorScheme.onError else LocalContentColor.current
    val fill = when {
        destructive -> MochiTheme.colorScheme.error
        hovered -> ink.copy(alpha = .1f)
        else -> Color.Transparent
    }
    MochiBarGroupItem(onClick, Modifier.hoverable(interaction).semantics { contentDescription = label }) {
        Box(Modifier.size(34.dp).background(fill, CircleShape), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(16.dp)) {
                val pen = 1.5.dp.toPx()
                fun line(x1: Int, y1: Int, x2: Int, y2: Int) {
                    val unit = size.width / 16f
                    drawLine(ink, Offset(x1 * unit, y1 * unit), Offset(x2 * unit, y2 * unit), pen, StrokeCap.Round)
                }
                when (action) {
                    WindowAction.Minimize -> line(2, 8, 14, 8)
                    WindowAction.Close -> { line(3, 3, 13, 13); line(3, 13, 13, 3) }
                    WindowAction.Maximize -> drawRoundRect(ink, Offset(2.5.dp.toPx(), 2.5.dp.toPx()), Size(11.dp.toPx(), 11.dp.toPx()),
                        androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()), style = Stroke(pen))
                    WindowAction.Restore -> {
                        drawRoundRect(ink, Offset(2.dp.toPx(), 5.dp.toPx()), Size(9.dp.toPx(), 9.dp.toPx()),
                            androidx.compose.ui.geometry.CornerRadius(1.5.dp.toPx()), style = Stroke(pen))
                        line(5, 2, 14, 2); line(14, 2, 14, 11)
                    }
                }
            }
        }
    }
}
