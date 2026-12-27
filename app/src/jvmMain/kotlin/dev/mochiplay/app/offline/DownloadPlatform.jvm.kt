package dev.mochiplay.app.offline

import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

internal actual val downloadDispatcher: CoroutineDispatcher = Dispatchers.IO
internal actual fun <T> locked(monitor: Any, action: () -> T): T = synchronized(monitor, action)
internal actual fun newDownloadId(): String = UUID.randomUUID().toString()
internal actual fun usableSpace(path: String): Long? = File(path).let { file ->
    var root = file
    while (!root.exists()) root = root.parentFile ?: return null
    root.usableSpace.takeIf { it > 0L }
}
