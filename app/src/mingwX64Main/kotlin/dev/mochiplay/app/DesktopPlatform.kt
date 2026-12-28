@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package dev.mochiplay.app

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.mochiplay.i18n.*
import dev.mochiplay.provider.ImportedFile
import dev.mochiplay.provider.Network
import dev.mochiplay.provider.OutputMode
import dev.mochiplay.provider.PlaybackSession
import kotlinx.cinterop.*
import kotlinx.coroutines.*
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import platform.posix.memcpy
import platform.posix.memset
import platform.windows.*

class DesktopPlatform(private val scope: CoroutineScope) : Platform {
    override val filesDir = (shellFolder(CSIDL_LOCAL_APPDATA) / "MochiPlay").also {
        FileSystem.SYSTEM.createDirectories(it)
    }.toString()
    val musicFolder = (shellFolder(CSIDL_MYMUSIC) / "MochiPlay").toString()
    private val playback = DesktopPlayback(scope)
    override val player: PlaybackSession get() = playback

    fun bindMediaWindow(window: Long, store: AppStore) = playback.controls.bind(window.toCPointer()!!, store)
    private var filePicker: Job? = null

    init { initWindowsCache(filesDir) }

    override var initialNetwork = desktopNetwork()
        private set

    suspend fun observeNetwork(store: AppStore) {
        while (true) {
            delay(5_000)
            val network = withContext(Dispatchers.Default) { desktopNetwork() }
            if (initialNetwork != network) {
                initialNetwork = network
                store.updateNetwork(network)
            }
        }
    }

    @Composable
    override fun Video(modifier: Modifier) = playback.Video(modifier)

    override fun releaseMusicAccess() {
        filePicker?.cancel()
        filePicker = null
    }

    override fun pickMusic(directory: Boolean, onPicked: (List<ImportedFile>) -> Unit) {
        releaseMusicAccess()
        filePicker = scope.launch {
            val selection = if (directory) pickFolder() else pickFiles()
            val files = try {
                withContext(Dispatchers.Default) { importMedia(selection, filesDir.toPath() / "local" / "covers") }
            } catch (e: CancellationException) {
                throw e
            } catch (_: MissingMpv) {
                showWarning(text(Res.string.desktop_runtime_missing))
                emptyList()
            } catch (_: Exception) {
                showWarning(text(Res.string.desktop_open_failed))
                emptyList()
            }
            onPicked(files)
        }
    }

    override fun share(text: String) {
        if (!copyText(text)) showWarning(dev.mochiplay.i18n.text(Res.string.desktop_clipboard_busy))
    }

    override fun openLink(url: String) {
        if (!webUrl.matches(url) || !openWithShell(url)) showWarning(text(Res.string.desktop_link_error))
    }

    override val outputModes = OutputMode.entries
    override val canSelectOutput get() = true

    override fun selectOutput() {
        if (!openWithShell("ms-settings:sound")) showWarning(text(Res.string.desktop_sound_settings))
    }
}

private val webUrl = Regex("""https?://[^\s\\/:?#@\p{Cc}]+(?::\d{1,5})?(?:[/?#][^\s\\\p{Cc}]*)?""", RegexOption.IGNORE_CASE)

private fun openWithShell(target: String): Boolean =
    ShellExecuteW(GetActiveWindow(), "open", target, null, null, SW_SHOWNORMAL).toLong() > 32L

private fun showWarning(message: String) {
    MessageBoxW(GetActiveWindow(), message, text(Res.string.desktop_app_name), MB_ICONWARNING.toUInt())
}

private fun desktopNetwork() = memScoped {
    val flags = alloc<UIntVar>()
    if (InternetGetConnectedState(flags.ptr, 0u) != 0) Network.WIFI else Network.OFFLINE
}

private fun shellFolder(id: Int): Path = memScoped {
    val path = allocArray<UShortVar>(MAX_PATH)
    // Match the existing desktop data location, including redirected profiles.
    if (id == CSIDL_LOCAL_APPDATA && GetEnvironmentVariableW("LOCALAPPDATA", path, MAX_PATH.toUInt()).toInt() in 1 until MAX_PATH) {
        return@memScoped path.toKString().toPath()
    }
    if (SHGetFolderPathW(null, id, null, 0u, path) == 0) return@memScoped path.toKString().toPath()
    check(GetEnvironmentVariableW("USERPROFILE", path, MAX_PATH.toUInt()).toInt() in 1 until MAX_PATH)
    path.toKString().toPath() / if (id == CSIDL_MYMUSIC) "Music" else "AppData/Local"
}

private fun copyText(value: String): Boolean = memScoped {
    val owner = GetActiveWindow() ?: return false
    val size = (value.length.toULong() + 1u) * 2u
    val memory = GlobalAlloc(GMEM_MOVEABLE.toUInt(), size) ?: return false
    var transferred = false
    try {
        val dest = GlobalLock(memory) ?: return false
        try { memcpy(dest, value.wcstr.ptr, size) } finally { GlobalUnlock(memory) }
        if (OpenClipboard(owner) == 0) return false
        try {
            transferred = EmptyClipboard() != 0 && SetClipboardData(CF_UNICODETEXT.toUInt(), memory) != null
        } finally { CloseClipboard() }
        transferred
    } finally {
        // SetClipboardData takes ownership only on success.
        if (!transferred) GlobalFree(memory)
    }
}

private fun pickFolder(): List<Path> = memScoped {
    val com = CoInitializeEx(null, COINIT_APARTMENTTHREADED)
    try {
        val info = alloc<BROWSEINFOW>()
        memset(info.ptr, 0, sizeOf<BROWSEINFOW>().convert())
        info.hwndOwner = GetActiveWindow()
        info.lpszTitle = text(Res.string.desktop_music_folder).wcstr.ptr
        info.pszDisplayName = allocArray<UShortVar>(MAX_PATH)
        info.ulFlags = (BIF_RETURNONLYFSDIRS or if (com >= 0) BIF_USENEWUI else 0).toUInt()
        val item = SHBrowseForFolderW(info.ptr) ?: return emptyList()
        try {
            val path = allocArray<UShortVar>(MAX_PATH)
            if (SHGetPathFromIDListW(item, path) != 0) listOf(path.toKString().toPath()) else emptyList()
        } finally { CoTaskMemFree(item) }
    } finally { if (com >= 0) CoUninitialize() }
}

private fun pickFiles(): List<Path> = memScoped {
    val title = text(Res.string.desktop_pick_media)
    val filter = mediaExtensions.joinToString(";") { "*.$it" }
    val capacity = 65_536
    val paths = allocArray<UShortVar>(capacity)
    memset(paths, 0, (capacity * 2).convert())
    val info = alloc<OPENFILENAMEW>()
    memset(info.ptr, 0, sizeOf<OPENFILENAMEW>().convert())
    info.lStructSize = sizeOf<OPENFILENAMEW>().toUInt()
    info.hwndOwner = GetActiveWindow()
    info.lpstrTitle = title.wcstr.ptr
    info.lpstrFilter = "$title\u0000$filter\u0000".wcstr.ptr
    info.lpstrFile = paths
    info.nMaxFile = capacity.toUInt()
    info.Flags = (OFN_EXPLORER or OFN_ALLOWMULTISELECT or OFN_FILEMUSTEXIST or OFN_NOCHANGEDIR).toUInt()
    if (GetOpenFileNameW(info.ptr) == 0) {
        if (CommDlgExtendedError() != 0u) showWarning(text(Res.string.desktop_open_failed))
        return emptyList()
    }
    // A single selection is an absolute path. Multiple selections are directory\0name\0name\0\0.
    val first = paths.toKString()
    var index = first.length + 1
    val root = first.toPath()
    if (index >= capacity || paths[index] == 0.toUShort()) return listOf(root)
    buildList {
        while (index < capacity && paths[index] != 0.toUShort()) {
            val name = (paths + index)!!.toKString()
            add(root / name)
            index += name.length + 1
        }
    }
}
