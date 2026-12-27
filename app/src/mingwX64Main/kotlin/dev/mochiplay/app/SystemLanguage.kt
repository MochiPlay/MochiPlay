package dev.mochiplay.app

import kotlinx.cinterop.*
import platform.windows.GetUserDefaultLocaleName
import platform.windows.WCHARVar

@OptIn(ExperimentalForeignApi::class)
internal actual fun systemLanguageTag(): String = memScoped {
    val name = allocArray<WCHARVar>(85)
    if (GetUserDefaultLocaleName(name, 85) > 0) name.toKString() else "en"
}
