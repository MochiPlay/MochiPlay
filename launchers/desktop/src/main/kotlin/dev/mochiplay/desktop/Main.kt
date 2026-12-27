package dev.mochiplay.desktop

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.*
import dev.mochiplay.app.*
import dev.mochiplay.i18n.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Image
import java.awt.Dimension
import java.awt.GraphicsEnvironment
import java.io.File

@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    val platform = DesktopPlatform()
    val root = platform.filesDir
    // Finish resource initialization before Compose takes its first snapshot.
    runBlocking(Dispatchers.IO) { prepareLanguage(root) }
    val store = AppStore(platform, builtInProvider(root))
    val minimum = Dimension(380, 550)
    application {
        LaunchedEffect(store) { platform.observeNetwork(store) }
        LaunchedEffect(store.language) {
            val folder = File(System.getProperty("user.home"), "Music/MochiPlay")
            store.downloads.setDirectories(mapOf(musicFolderLabel() to folder.absolutePath))
        }
        val icon = remember {
            val loader = Thread.currentThread().contextClassLoader
            val bytes = checkNotNull(loader.getResourceAsStream("mochiplay.png")).use { it.readBytes() }
            BitmapPainter(Image.makeFromEncoded(bytes).toComposeImageBitmap(), filterQuality = FilterQuality.Medium)
        }
        val workArea = remember { GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds }
        val state = rememberWindowState(
            position = WindowPosition(Alignment.Center),
            width = (workArea.width - 48).coerceIn(minimum.width, 1280).dp,
            height = (workArea.height - 48).coerceIn(minimum.height, 840).dp
        )
        val close = { store.close(); exitApplication() }
        Window(
            title = text(Res.string.desktop_app_name), icon = icon, state = state,
            decoration = WindowDecoration.Undecorated(
                resizerThickness = if (state.placement == WindowPlacement.Floating) 6.dp else 0.dp
            ),
            onCloseRequest = close
        ) {
            LaunchedEffect(window) { window.minimumSize = minimum }
            MochiPlayApp(store) { DesktopTitleBar(state, icon, close) }
        }
    }
}
