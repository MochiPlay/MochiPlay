package dev.mochiplay.app

import java.util.Locale

// The JVM captures the OS display locale at startup. Keep it independent of UI overrides.
private val hostLanguage = Locale.getDefault(Locale.Category.DISPLAY).toLanguageTag()
internal actual fun systemLanguageTag(): String = hostLanguage
