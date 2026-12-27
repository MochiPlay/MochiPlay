package dev.mochiplay.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.rememberWindowState
import com.compose.sdl.*
import dev.mochiplay.app.*
import dev.mochiplay.i18n.*
import dev.mochiplay.provider.registry.appleMusicProvider
import ui.feice.mochi.shape.mochiWindowInput

fun main() = nativeComposeApp {
    val scope = rememberCoroutineScope()
    val platform = remember { DesktopPlatform(scope) }
    // Publish the catalog outside the initial composition snapshot before library workers start.
    val store = produceState<AppStore?>(null, platform) {
        prepareLanguage(platform.filesDir)
        val app = AppStore(platform, appleMusicProvider(platform.filesDir))
        value = app
        awaitDispose { app.close() }
    }.value ?: return@nativeComposeApp
    LaunchedEffect(store) { platform.observeNetwork(store) }
    LaunchedEffect(store.language) {
        store.downloads.setDirectories(mapOf(musicFolderLabel() to platform.musicFolder))
    }
    val state = rememberWindowState(width = 1160.dp, height = 760.dp)
    val chrome = remember { WindowsChrome(state, ::exitApplication) }
    Window(
        onCloseRequest = ::exitApplication,
        undecorated = true,
        title = text(Res.string.desktop_app_name),
        state = state,
        gpu = GpuMode.OpenGL,
        icon = remember { AppWindowIcon(light = listOf("icon/mochiplay.rgba")) },
    ) {
        CompositionLocalProvider(LocalWindowChrome provides chrome) {
            Box(Modifier.fillMaxSize().mochiWindowInput()) { MochiPlayApp(store) }
        }
    }
}
