package dev.mochiplay.app

import android.app.Application
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Environment
import androidx.compose.runtime.snapshotFlow
import dev.mochiplay.app.offline.DownloadStatus
import dev.mochiplay.i18n.*
import dev.mochiplay.provider.Network
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Observers have the same lifetime as the shared store, not the Activity. */
internal class AndroidTransfers(private val app: Application) {
    private val connectivity = requireNotNull(app.getSystemService(ConnectivityManager::class.java))
    val network: Network get() {
        val capabilities = connectivity.getNetworkCapabilities(connectivity.activeNetwork) ?: return Network.OFFLINE
        return when {
            !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) -> Network.OFFLINE
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> Network.CELLULAR
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> Network.WIFI
            connectivity.isActiveNetworkMetered -> Network.CELLULAR
            else -> Network.WIFI
        }
    }

    fun connect(store: AppStore, scope: CoroutineScope, requestNotifications: () -> Unit) {
        val downloads = store.downloads
        val roots = app.getExternalFilesDirs(null).filterNotNull()
            .filter { Environment.getExternalStorageState(it) == Environment.MEDIA_MOUNTED }
        scope.launch {
            snapshotFlow { store.language }.collect {
                downloads.setDirectories(buildMap {
                    roots.forEachIndexed { index, file ->
                        val name = if (Environment.isExternalStorageRemovable(file)) text(Res.string.android_storage_removable)
                            else text(Res.string.android_storage_device)
                        val label = if (containsKey(name)) text(Res.string.android_storage_numbered, name, (index + 1).toString()) else name
                        put(label, file.absolutePath)
                    }
                })
            }
        }
        val callback = object : ConnectivityManager.NetworkCallback() {
            var last = store.network
            fun update() {
                scope.launch {
                    val current = network
                    if (current != last) {
                        last = current
                        store.updateNetwork(current)
                    }
                }
            }
            override fun onAvailable(network: android.net.Network) = update()
            override fun onLost(network: android.net.Network) = update()
            override fun onCapabilitiesChanged(network: android.net.Network, capabilities: NetworkCapabilities) = update()
        }
        if (Build.VERSION.SDK_INT >= 24) connectivity.registerDefaultNetworkCallback(callback)
        else connectivity.registerNetworkCallback(NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), callback)
        callback.update()
        scope.launch {
            downloads.items.map { rows -> rows.any { it.status == DownloadStatus.DOWNLOADING } }
                .distinctUntilChanged().collect { active ->
                    if (!active) return@collect
                    val intent = Intent(app, MochiDownloadService::class.java)
                    try {
                        if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(intent) else app.startService(intent)
                    } catch (_: IllegalStateException) {
                        downloads.pauseAll()
                        store.toast(text(Res.string.android_download_restricted))
                        return@collect
                    }
                    requestNotifications()
                }
        }
    }
}
