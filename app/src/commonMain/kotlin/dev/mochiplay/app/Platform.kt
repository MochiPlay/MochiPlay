package dev.mochiplay.app

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.mochiplay.provider.*

/** Platform services owned by the launcher, shared across composition changes. */
interface Platform {
    val initialNetwork: Network get() = Network.WIFI
    val player: PlaybackSession
    val filesDir: String
    fun pickMusic(directory: Boolean, onPicked: (List<ImportedFile>) -> Unit)
    fun share(text: String)
    fun openLink(url: String)
    fun selectOutput()
    fun releaseMusicAccess() {}
    val canSelectOutput: Boolean get() = false
    val outputModes: List<OutputMode> get() = emptyList()
    @Composable fun Video(modifier: Modifier)
}
