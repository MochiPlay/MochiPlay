package dev.mochiplay.app

import android.Manifest
import android.app.Application
import java.io.File
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaRouter2
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree
import androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import dev.mochiplay.i18n.*
import dev.mochiplay.provider.ImportedFile
import dev.mochiplay.provider.OutputMode
import dev.mochiplay.provider.PlaybackSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

interface AndroidPlatformOwner {
    val platform: AndroidPlatform
    val store: AppStore
}

class AndroidPlatform(private val app: Application) : Platform {
    internal val playback = AndroidPlayback(app)
    internal val lyrics = if (Build.VERSION.SDK_INT >= 26) AndroidLyricPublisher() else null
    override val player: PlaybackSession get() = playback
    override val outputModes = buildList {
        add(OutputMode.STANDARD)
        add(OutputMode.HIFI)
        if (Build.VERSION.SDK_INT >= 34) add(OutputMode.EXCLUSIVE)
    }
    override val filesDir: String = app.filesDir.absolutePath
    init { CoverCache.setCacheDir(File(app.filesDir, "covers").absolutePath) }
    private val documents = MusicDocuments(app)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var host: Host? = null
    private var picked: ((List<ImportedFile>) -> Unit)? = null
    private var importing: Job? = null
    private val transfers = AndroidTransfers(app)
    override val initialNetwork get() = transfers.network

    fun connect(store: AppStore) {
        transfers.connect(store, scope, ::requestNotifications)
        lyrics?.connect(store)
    }

    private fun requestNotifications() {
        val current = host ?: return
        if (Build.VERSION.SDK_INT < 33 || app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        val preferences = app.getSharedPreferences("permissions", Context.MODE_PRIVATE)
        if (!preferences.getBoolean("requested_notifications", false)) {
            preferences.edit().putBoolean("requested_notifications", true).apply()
            current.notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // Registration order is stable across recreation; only the launchers hold the Activity.
    private inner class Host(val activity: ComponentActivity) {
        val files = activity.registerForActivityResult(OpenMultipleDocuments()) { finishPick(it, false) }
        val tree = activity.registerForActivityResult(OpenDocumentTree()) { finishPick(listOfNotNull(it), true) }
        val notifications = activity.registerForActivityResult(RequestPermission()) { /* Playback works independently. */ }
    }

    fun attach(activity: ComponentActivity) { host = Host(activity) }
    fun detach(activity: ComponentActivity) { if (host?.activity === activity) host = null }

    override fun pickMusic(directory: Boolean, onPicked: (List<ImportedFile>) -> Unit) {
        val current = host
        if (current == null || picked != null || importing?.isActive == true) {
            onPicked(emptyList())
            return
        }
        picked = onPicked
        try {
            // Some document providers expose LRC and TTML sidecars as application/octet-stream.
            if (directory) current.tree.launch(null) else current.files.launch(arrayOf("*/*"))
        } catch (_: ActivityNotFoundException) {
            message(text(Res.string.android_no_picker))
            finishPick(emptyList(), directory)
        }
    }

    private fun finishPick(uris: List<Uri>, directory: Boolean) {
        val callback = picked ?: return
        picked = null
        if (uris.isEmpty()) {
            callback(emptyList())
            return
        }
        importing = scope.launch {
            val result = withContext(Dispatchers.IO) { documents.read(uris, directory) }
            if (result.isEmpty()) message(text(Res.string.android_no_media))
            callback(result)
        }
    }

    override fun releaseMusicAccess() {
        picked = null
        val pending = importing
        pending?.cancel()
        importing = scope.launch {
            pending?.join()
            withContext(Dispatchers.IO) { documents.revoke() }
        }
    }

    override fun share(text: String) {
        val share = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        open(Intent.createChooser(share, null))
    }

    override fun openLink(url: String) {
        val uri = Uri.parse(url)
        if (uri.scheme in listOf("https", "http") && !uri.host.isNullOrBlank()) open(Intent(Intent.ACTION_VIEW, uri))
        else message(text(Res.string.android_invalid_link))
    }

    private fun open(intent: Intent) {
        try {
            host?.activity?.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            message(text(Res.string.android_no_handler))
        }
    }

    override val canSelectOutput get() = Build.VERSION.SDK_INT >= 34
    override fun selectOutput() {
        if (Build.VERSION.SDK_INT >= 34 && !MediaRouter2.getInstance(app).showSystemOutputSwitcher()) {
            message(text(Res.string.android_output_unavailable))
        }
    }

    private fun message(text: String) = Toast.makeText(app, text, Toast.LENGTH_SHORT).show()

    @OptIn(UnstableApi::class)
    @Composable
    override fun Video(modifier: Modifier) {
        AndroidView(
            modifier = modifier,
            factory = { context -> PlayerView(context).apply {
                useController = false
                setEnableComposeSurfaceSyncWorkaround(true)
            } },
            onRelease = { it.player = null },
            update = { it.player = playback.exo }
        )
    }
}
