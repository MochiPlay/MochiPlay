package dev.mochiplay.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import dev.mochiplay.app.offline.DownloadItem
import dev.mochiplay.app.offline.DownloadStatus
import dev.mochiplay.app.offline.Downloads
import dev.mochiplay.i18n.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** A foreground lifetime and notification only. Downloads owns the transfer and its persisted index. */
class MochiDownloadService : Service() {
    private lateinit var downloads: Downloads
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observer: Job? = null
    private val channel = "music_downloads"
    private val notificationId = 241

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        downloads = (application as AndroidPlatformOwner).store.downloads
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(
                NotificationChannel(channel, text(Res.string.android_download_channel), NotificationManager.IMPORTANCE_LOW))
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val current = downloads.items.value.firstOrNull { it.status == DownloadStatus.DOWNLOADING }
        startForeground(notificationId, notification(current))
        if (intent?.action == "pause") downloads.pauseAll()
        observer?.cancel()
        observer = scope.launch {
            downloads.items.collect { items ->
                val active = items.firstOrNull { it.status == DownloadStatus.DOWNLOADING }
                if (active == null) stopSelf(startId)
                else {
                    startForeground(notificationId, notification(active))
                    delay(500)
                }
            }
        }
        return START_NOT_STICKY
    }

    @Suppress("DEPRECATION")
    private fun notification(item: DownloadItem?): Notification {
        val launch = requireNotNull(packageManager.getLaunchIntentForPackage(packageName))
        val pause = Intent(this, MochiDownloadService::class.java).setAction("pause")
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, channel) else Notification.Builder(this)
        val progress = item?.progress
        return builder.setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
            .setContentTitle(text(Res.string.android_downloading)).setContentText(item?.track?.title)
            .setProgress(100, ((progress ?: 0f) * 100).toInt(), progress == null)
            .setContentIntent(PendingIntent.getActivity(this, 0, launch, flags))
            .addAction(android.R.drawable.ic_media_pause, text(Res.string.android_pause_downloads), PendingIntent.getService(this, 0, pause, flags))
            .build()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        downloads.pauseAll()
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
