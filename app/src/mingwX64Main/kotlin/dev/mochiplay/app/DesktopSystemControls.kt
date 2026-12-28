@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package dev.mochiplay.app

import dev.mochiplay.provider.Action
import dev.mochiplay.provider.PlaybackSession
import dev.mochiplay.provider.PlaybackState
import dev.mochiplay.provider.Track
import kotlinx.cinterop.*
import platform.windows.*
import kotlin.math.abs

/** One transport per SDL window, including while the outgoing deck is fading. */
internal class DesktopSystemControls(private val player: PlaybackSession) {
    private var window: HWND? = null
    private var reference: StableRef<DesktopSystemControls>? = null
    private var store: AppStore? = null
    private var track: Track? = null
    private var session: COpaquePointer? = null
    private var last: PlaybackState? = null

    fun bind(hwnd: HWND, app: AppStore): () -> Unit {
        val ref = StableRef.create(this)
        if (SetWindowSubclass(hwnd, mediaProc, SUBCLASS_ID, ref.asCPointer().toLong().toULong()) == 0) {
            ref.dispose()
            return {}
        }
        window = hwnd
        reference = ref
        store = app
        track?.let {
            attach(it)
            update(player.state.value)
        }
        return { if (reference == ref) unbind() }
    }

    fun unbind() {
        val hwnd = window ?: return
        closeSession()
        RemoveWindowSubclass(hwnd, mediaProc, SUBCLASS_ID)
        window = null
        store = null
        reference?.dispose()
        reference = null
    }

    fun attach(item: Track) {
        track = item
        last = null
        val hwnd = window ?: return
        val api = smtc ?: return
        val handle = session ?: api.open(hwnd, MEDIA_MESSAGE)?.also { session = it } ?: return
        val skip = !item.live && store?.can(Action.SKIP, item) == true
        memScoped {
            val cover = item.cover?.let { windowsFilePath(it) ?: it }
            val result = api.track(handle, item.title.wcstr.ptr, item.artist.wcstr.ptr, item.album.wcstr.ptr,
                cover?.wcstr?.ptr, if (skip) 1 else 0)
            if (result < 0) {
                OutputDebugStringW("MochiPlay: SMTC metadata failed ($result)")
                closeSession()
            }
        }
    }

    fun update(state: PlaybackState) {
        val handle = session ?: return
        val item = track ?: return
        if (item.ref != state.ref) return
        val previous = last
        if (previous != null && state.status == previous.status && state.durationMs == previous.durationMs &&
            state.rate == previous.rate && (item.live || state.positionMs == previous.positionMs ||
                state.playing && abs(state.positionMs - previous.positionMs) < 1000)) return
        val duration = if (item.live) 0L else state.durationMs.coerceAtLeast(0)
        val result = smtc!!.update(handle, state.status, state.positionMs.coerceIn(0, duration), duration, state.rate.toDouble())
        if (result < 0) OutputDebugStringW("MochiPlay: SMTC timeline failed ($result)")
        last = state
    }

    private fun closeSession() {
        val handle = session ?: return
        session = null
        last = null
        smtc!!.close(handle)
    }

    fun detach() {
        track = null
        closeSession()
    }

    fun handle(command: Int, position: Long? = null): Boolean {
        val app = store ?: return false
        val item = track ?: return false
        if (item.ref != app.current?.ref || item.ref != player.state.value.ref) return false
        when (command) {
            0 -> if (position != null && session != null && !item.live) app.seek(position) else return false
            APPCOMMAND_MEDIA_PLAY -> if (!player.state.value.playing) app.toggle()
            APPCOMMAND_MEDIA_PAUSE -> player.pause()
            APPCOMMAND_MEDIA_PLAY_PAUSE -> app.toggle()
            APPCOMMAND_MEDIA_NEXTTRACK -> if (!item.live) app.next()
            APPCOMMAND_MEDIA_PREVIOUSTRACK -> if (!item.live) app.previous()
            APPCOMMAND_MEDIA_STOP -> {
                player.pause()
                if (!item.live) app.seek(0)
            }
            else -> return false
        }
        return true
    }
}

// Windows.Media.MediaPlaybackStatus ABI values.
private val PlaybackState.status: Int get() = when {
    ended || error != null -> 2 // Stopped
    buffering -> 1 // Changing
    playing -> 3 // Playing
    else -> 4 // Paused
}

private const val SUBCLASS_ID = 0x4D50uL
private const val MEDIA_MESSAGE = 0x8D50u // WM_APP + private offset
private val mediaProc: SUBCLASSPROC = staticCFunction { hwnd: HWND?, message: UInt, w: ULong, l: Long, _: ULong, data: ULong ->
    if (message == MEDIA_MESSAGE || message.toInt() == WM_APPCOMMAND || message.toInt() == WM_NCDESTROY) {
        val controls = data.toLong().toCPointer<ByteVar>()!!.asStableRef<DesktopSystemControls>().get()
        when {
            message.toInt() == WM_NCDESTROY -> controls.unbind()
            message == MEDIA_MESSAGE -> {
                controls.handle(w.toInt(), l)
                return@staticCFunction 0L
            }
            controls.handle((l shr 16).toInt() and 0xFFF) -> return@staticCFunction 1L
        }
    }
    DefSubclassProc(hwnd, message, w, l)
}

private typealias Wide = CPointer<UShortVar>?
private class SmtcApi(library: HMODULE) {
    val open = GetProcAddress(library, "smtc_open")!!.reinterpret<CFunction<(HWND?, UInt) -> COpaquePointer?>>()
    val track = GetProcAddress(library, "smtc_track")!!
        .reinterpret<CFunction<(COpaquePointer?, Wide, Wide, Wide, Wide, Int) -> Int>>()
    val update = GetProcAddress(library, "smtc_update")!!
        .reinterpret<CFunction<(COpaquePointer?, Int, Long, Long, Double) -> Int>>()
    val close = GetProcAddress(library, "smtc_close")!!.reinterpret<CFunction<(COpaquePointer?) -> Unit>>()
}

// Keep the module loaded for the process: revoked WinRT callbacks may still be returning.
private val smtc by lazy {
    val flags = LOAD_LIBRARY_SEARCH_APPLICATION_DIR or LOAD_LIBRARY_SEARCH_SYSTEM32
    LoadLibraryExW("MochiSmtc.dll", null, flags.toUInt())?.let(::SmtcApi)
        ?: run { OutputDebugStringW("MochiPlay: SMTC unavailable; using window media keys"); null }
}
