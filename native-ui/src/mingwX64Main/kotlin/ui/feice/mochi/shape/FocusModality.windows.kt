package ui.feice.mochi.shape

import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput

// The SDL host delivers presses via Compose rather than a global AWT listener.
internal actual fun installPlatformFocusModality() = Unit

fun Modifier.mochiWindowInput(): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            if (awaitPointerEvent(PointerEventPass.Initial).type == PointerEventType.Press) {
                MochiFocusModality.notifyWindowPointerPress()
            }
        }
    }
}
