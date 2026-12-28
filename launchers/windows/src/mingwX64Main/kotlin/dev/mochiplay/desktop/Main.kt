package dev.mochiplay.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.rememberWindowState
import com.compose.sdl.*
import dev.mochiplay.app.*
import dev.mochiplay.i18n.*
import dev.mochiplay.nativeui.bindWindowGlass
import dev.mochiplay.nativeui.unbindWindowGlass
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
    val chrome = remember(store) {
        WindowsChrome(state, ::exitApplication) { window -> platform.bindMediaWindow(window, store) }
    }
    Window(
        onCloseRequest = ::exitApplication,
        undecorated = true,
        transparent = true,
        title = text(Res.string.desktop_app_name),
        state = state,
        gpu = GpuMode.OpenGL,
        icon = remember {
            AppWindowIcon(light = listOf(16, 24, 32, 48, 64, 128, 256).map { "icon/mochiplay-$it.rgba" })
        },
    ) {
        CompositionLocalProvider(LocalWindowChrome provides chrome) {
            Box(Modifier.fillMaxSize().mochiWindowInput()) { MochiPlayApp(store) }
        }
    }
    DisposableEffect(chrome) {
        val detach = attachWindowRenderer(chrome)
        onDispose { detach() }
    }
}

// The pinned SDL bridge only exposes a public onFrame probe that forces continuous
// rendering. Use the window's regular frame path just while Win32 owns the event loop.
@Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")
private fun ApplicationScope.attachWindowRenderer(chrome: WindowsChrome): () -> Unit {
    val window = (this as ApplicationScopeImpl).runtime.windows.singleOrNull() ?: return {}
    // App content is recorded in a Picture. Only the host root sees the live GL surface.
    val root = window.host.rootNode
    val original = root.modifier
    root.modifier = original.drawWithContent {
        bindWindowGlass(drawContext.canvas)
        drawContent()
    }
    chrome.renderResizeFrame = { window.renderFrame() }
    return {
        chrome.renderResizeFrame = null
        if (root.isAttached) root.modifier = original
        unbindWindowGlass()
    }
}
