package dev.mochiplay.app

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.mochiplay.i18n.*
import dev.mochiplay.provider.ImportedFile
import dev.mochiplay.provider.OutputMode
import dev.mochiplay.provider.PlaybackSession
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.awt.KeyboardFocusManager
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.io.File
import java.net.URI
import java.nio.file.Files
import javax.swing.JFileChooser
import javax.swing.JOptionPane
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class DesktopPlatform : Platform {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    override var initialNetwork = desktopNetwork()
        private set

    suspend fun observeNetwork(store: AppStore) {
        while (true) {
            kotlinx.coroutines.delay(5_000)
            val current = withContext(Dispatchers.IO) { desktopNetwork() }
            if (current != initialNetwork) {
                initialNetwork = current
                store.updateNetwork(current)
            }
        }
    }

    private fun desktopNetwork(): dev.mochiplay.provider.Network {
        val connected = try {
            java.net.NetworkInterface.getNetworkInterfaces().asSequence().any { adapter ->
                adapter.isUp && !adapter.isLoopback && adapter.inetAddresses.asSequence().any {
                    !it.isLinkLocalAddress && !it.isLoopbackAddress
                }
            }
        } catch (_: java.net.SocketException) {
            // An unavailable adapter list is not evidence of a lost connection.
            true
        }
        return if (connected) dev.mochiplay.provider.Network.WIFI else dev.mochiplay.provider.Network.OFFLINE
    }
    private var filePicker: Job? = null
    private val playback = DesktopPlayback(scope)
    override val player: PlaybackSession get() = playback
    override val filesDir: String = run {
        val home = System.getProperty("user.home")
        val base = when {
            isWindows -> File(System.getenv("LOCALAPPDATA") ?: home, "MochiPlay")
            os.startsWith("Mac") -> File(home, "Library/Application Support/MochiPlay")
            else -> File(System.getenv("XDG_DATA_HOME") ?: "$home/.local/share", "mochiplay")
        }
        Files.createDirectories(base.toPath()).toAbsolutePath().toString()
    }

    init { CoverCache.setCacheDir(File(filesDir, "covers").absolutePath) }

    @Composable
    override fun Video(modifier: Modifier) = playback.Video(modifier)

    override fun releaseMusicAccess() {
        filePicker?.cancel()
        filePicker = null
    }

    override fun pickMusic(directory: Boolean, onPicked: (List<ImportedFile>) -> Unit) {
        filePicker?.cancel()
        filePicker = scope.launch {
            val owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow
            val selection = if (directory) {
                val chooser = JFileChooser().apply {
                    dialogTitle = text(Res.string.desktop_music_folder)
                    fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
                    isAcceptAllFileFilterUsed = false
                }
                if (chooser.showDialog(owner, text(Res.string.desktop_select_folder)) == JFileChooser.APPROVE_OPTION) {
                    listOf(chooser.selectedFile)
                } else emptyList()
            } else {
                val picker = FileDialog(owner as? Frame, text(Res.string.desktop_pick_media), FileDialog.LOAD)
                try {
                    picker.isMultipleMode = true
                    picker.setFilenameFilter { _, name -> isMediaFile(File(name)) }
                    picker.isVisible = true
                    picker.files.toList()
                } finally {
                    picker.dispose()
                }
            }
            val imported = withContext(Dispatchers.IO) {
                importMedia(selection, File(filesDir, "local/covers"))
            }
            onPicked(imported)
        }
    }

    override fun share(text: String) = systemAction(text(Res.string.desktop_clipboard_busy)) {
        Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
    }

    override fun openLink(url: String) = systemAction(text(Res.string.desktop_link_error)) {
        val uri = URI(url)
        require(uri.scheme?.lowercase() in setOf("http", "https") && uri.host != null)
        Desktop.getDesktop().browse(uri)
    }

    override val outputModes = if (isWindows) OutputMode.entries else emptyList()
    override val canSelectOutput: Boolean
        get() = isWindows && Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)

    override fun selectOutput() = systemAction(text(Res.string.desktop_sound_settings)) {
        if (canSelectOutput) Desktop.getDesktop().browse(URI("ms-settings:sound"))
    }

    private fun systemAction(message: String, action: () -> Unit) {
        try {
            action()
        } catch (_: Exception) {
            JOptionPane.showMessageDialog(null, message, text(Res.string.desktop_app_name), JOptionPane.WARNING_MESSAGE)
        }
    }

    internal companion object {
        val os: String = System.getProperty("os.name")
        val isWindows = os.startsWith("Windows")
    }
}
