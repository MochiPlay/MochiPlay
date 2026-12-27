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
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Observers have the same lifetime as the shared store, not the Activity. */
internal class AndroidTransfers(private val app: Application) {
    private val connectivity = requireNotNull(app.getSystemService(ConnectivityManager::class.java))

    private fun classify(caps: NetworkCapabilities): Network? {
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return null
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> Network.WIFI
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> Network.CELLULAR
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> null // Resolve underlying transport below.
            connectivity.isActiveNetworkMetered -> Network.CELLULAR
            else -> Network.WIFI
        }
    }

    @Suppress("DEPRECATION")
    val network: Network get() {
        val activeCaps = connectivity.activeNetwork?.let(connectivity::getNetworkCapabilities)
        val activeIsVpn = activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        if (activeCaps != null && !activeIsVpn) {
            classify(activeCaps)?.let { return it }
        }
        // Check all networks so VPNs, dual-SIM, and Wi-Fi↔Cellular handoffs never falsely report OFFLINE.
        var sawCellular = false
        for (net in connectivity.allNetworks) {
            val caps = connectivity.getNetworkCapabilities(net) ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
            when (classify(caps)) {
                Network.WIFI -> return Network.WIFI
                Network.CELLULAR -> sawCellular = true
                else -> Unit
            }
        }
        if (sawCellular) return Network.CELLULAR
        if (activeCaps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true) {
            return if (connectivity.isActiveNetworkMetered) Network.CELLULAR else Network.WIFI
        }
        return Network.OFFLINE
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
            private var offlineCheck: Job? = null
            fun update() {
                scope.launch {
                    val current = network
                    if (current != Network.OFFLINE) {
                        offlineCheck?.cancel()
                        offlineCheck = null
                        if (current != store.network) store.updateNetwork(current)
                    } else if (offlineCheck?.isActive != true) {
                        // Debounce transient null activeNetwork during handoff or VPN reconnect.
                        offlineCheck = scope.launch {
                            delay(350)
                            val confirmed = network
                            if (confirmed != store.network) store.updateNetwork(confirmed)
                        }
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
