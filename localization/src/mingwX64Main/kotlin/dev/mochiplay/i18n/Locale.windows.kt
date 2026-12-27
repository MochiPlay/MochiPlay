package dev.mochiplay.i18n

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import com.compose.sdl.res.preferredLocaleProvider
import com.compose.sdl.res.preferredLocaleTagsProvider

// Compose Resources and Compose Text read separate SDL locale providers.
internal actual fun setProcessLocale(tag: String): String {
    val previous = preferredLocaleTagsProvider?.invoke()?.firstOrNull() ?: "en"
    val locale = tag.substringBefore('-') to tag.substringAfter('-', "")
    val tags = listOf(tag)
    preferredLocaleProvider = { locale }
    preferredLocaleTagsProvider = { tags }
    return previous
}

private val LocalLanguage = staticCompositionLocalOf { I18n.language }

@Composable
actual fun ProvideLanguage(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalLanguage provides I18n.language, content = content)
}
