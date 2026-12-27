package dev.mochiplay.i18n

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import java.util.Locale

internal actual fun setProcessLocale(tag: String): String {
    val previous = Locale.getDefault()
    Locale.setDefault(Locale.forLanguageTag(tag))
    return previous.toLanguageTag()
}

// Locale.current reads the JVM default without observing snapshot state. A
// static provider invalidates resource reads without discarding remember state.
private val LocalLanguage = staticCompositionLocalOf { I18n.language }

@Composable
actual fun ProvideLanguage(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalLanguage provides I18n.language, content = content)
}
