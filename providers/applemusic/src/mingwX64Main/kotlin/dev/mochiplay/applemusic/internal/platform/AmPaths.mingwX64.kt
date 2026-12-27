@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package dev.mochiplay.applemusic.internal.platform

import kotlinx.cinterop.UShortVar
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.toKString
import platform.windows.GetEnvironmentVariableW
import platform.windows.GetFullPathNameW
import platform.windows.GetTimeZoneInformation
import platform.windows.MAX_PATH
import platform.windows.TIME_ZONE_INFORMATION
import platform.windows.TIME_ZONE_ID_DAYLIGHT
import platform.windows.TIME_ZONE_ID_STANDARD
import kotlinx.cinterop.alloc
import kotlinx.cinterop.ptr

internal actual fun amPlatformAbsolutePath(path: String): String = memScoped {
    val capacity = GetFullPathNameW(path, 0u, null, null)
    if (capacity == 0u) return path
    val buffer = allocArray<UShortVar>(capacity.toInt())
    if (GetFullPathNameW(path, capacity, buffer, null) in 1u until capacity) {
        buffer.toKString()
    } else {
        path
    }
}

internal actual fun amPlatformLocalTimezoneOffsetMs(epochMs: Long): Int = memScoped {
    val tz = alloc<TIME_ZONE_INFORMATION>()
    val id = GetTimeZoneInformation(tz.ptr)
    val biasMinutes = when (id) {
        TIME_ZONE_ID_DAYLIGHT.toUInt() -> tz.Bias + tz.DaylightBias
        TIME_ZONE_ID_STANDARD.toUInt() -> tz.Bias + tz.StandardBias
        else -> tz.Bias
    }
    // Windows Bias is UTC - local in minutes; invert to match Java TimeZone.getOffset (local - UTC in ms).
    -biasMinutes * 60_000
}

internal actual fun amPlatformUserHome(): String? = memScoped {
    val buf = allocArray<UShortVar>(MAX_PATH)
    val len = GetEnvironmentVariableW("USERPROFILE", buf, MAX_PATH.toUInt()).toInt()
    if (len in 1 until MAX_PATH) buf.toKString() else null
}

internal actual fun amPlatformIsWindows(): Boolean = true
