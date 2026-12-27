@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlin.uuid.ExperimentalUuidApi::class)

package dev.mochiplay.app.offline

import kotlinx.atomicfu.locks.ReentrantLock
import kotlinx.atomicfu.locks.withLock
import kotlinx.cinterop.*
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlin.uuid.Uuid
import platform.windows.GetDiskFreeSpaceExW

private val downloadLock = ReentrantLock()

internal actual val downloadDispatcher: CoroutineDispatcher = Dispatchers.Default
internal actual fun <T> locked(monitor: Any, action: () -> T): T = downloadLock.withLock(action)
internal actual fun newDownloadId(): String = Uuid.random().toString()
internal actual fun usableSpace(path: String): Long? = memScoped {
    val available = alloc<ULongVar>()
    if (GetDiskFreeSpaceExW(path, available.ptr.reinterpret(), null, null) == 0) null else available.value.toLong()
}
