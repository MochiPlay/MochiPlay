package dev.mochiplay.app

import android.content.res.Resources
import android.os.Build

@Suppress("DEPRECATION")
internal actual fun systemLanguageTag(): String {
    val configuration = Resources.getSystem().configuration
    return if (Build.VERSION.SDK_INT >= 24) configuration.locales[0].toLanguageTag()
    else configuration.locale.toLanguageTag()
}
