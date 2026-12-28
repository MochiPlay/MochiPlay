@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package dev.mochiplay.app

import dev.mochiplay.provider.Kind
import dev.mochiplay.provider.PlaybackSession
import dev.mochiplay.provider.Transport
import kotlinx.cinterop.*
import platform.windows.*

/** Let SDL keep its window procedure; only consume media commands while a track is open. */
internal class DesktopSystemControls(private val player: PlaybackSession) {
    private var window: HWND? = null
    private var reference: StableRef<DesktopSystemControls>? = null

    fun update(state: dev.mochiplay.provider.PlaybackState) = Unit

    fun attach(item: dev.mochiplay.provider.Track) {
        if (window != null) return
        val hwnd = GetActiveWindow() ?: return
        val ref = StableRef.create(this)
        if (SetWindowSubclass(hwnd, mediaProc, SUBCLASS_ID, ref.asCPointer().toLong().toULong()) == 0) {
            ref.dispose()
            return
        }
        window = hwnd
        reference = ref
    }

    fun detach() {
        val hwnd = window ?: return
        RemoveWindowSubclass(hwnd, mediaProc, SUBCLASS_ID)
        window = null
        reference?.dispose()
        reference = null
    }

    fun handle(command: Int): Boolean {
        val state = player.state.value
        val live = state.ref?.kind == Kind.STATION
        when (command) {
            APPCOMMAND_MEDIA_PLAY -> player.play()
            APPCOMMAND_MEDIA_PAUSE -> player.pause()
            APPCOMMAND_MEDIA_PLAY_PAUSE -> if (state.playing) player.pause() else player.play()
            APPCOMMAND_MEDIA_NEXTTRACK -> if (!live) player.onTransport(Transport.NEXT)
            APPCOMMAND_MEDIA_PREVIOUSTRACK -> if (!live) player.onTransport(Transport.PREVIOUS)
            APPCOMMAND_MEDIA_STOP -> {
                player.pause()
                if (!live) player.seek(0)
            }
            else -> return false
        }
        return true
    }
}

private const val SUBCLASS_ID = 0x4D50uL
private val mediaProc: SUBCLASSPROC = staticCFunction { hwnd: HWND?, message: UInt, w: ULong, l: Long, _: ULong, data: ULong ->
    if (message.toInt() == WM_APPCOMMAND || message.toInt() == WM_NCDESTROY) {
        val controls = data.toLong().toCPointer<ByteVar>()!!.asStableRef<DesktopSystemControls>().get()
        if (message.toInt() == WM_NCDESTROY) controls.detach()
        else if (controls.handle((l shr 16).toInt() and 0xFFF)) return@staticCFunction 1L
    }
    DefSubclassProc(hwnd, message, w, l)
}
