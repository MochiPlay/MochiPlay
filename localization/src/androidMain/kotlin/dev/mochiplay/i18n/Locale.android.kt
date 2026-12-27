package dev.mochiplay.i18n

import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalConfiguration
import java.util.Locale

internal actual fun setProcessLocale(tag: String): String {
    if (Build.VERSION.SDK_INT >= 24) {
        // Preserve the complete ordered list across the temporary resource lookup.
        val previous = LocaleList.getDefault().toLanguageTags()
        LocaleList.setDefault(LocaleList.forLanguageTags(tag))
        return previous
    }
    val previous = Locale.getDefault()
    Locale.setDefault(Locale.forLanguageTag(tag))
    return previous.toLanguageTag()
}

private val LocalLanguage = staticCompositionLocalOf { I18n.language }

@Composable
actual fun ProvideLanguage(content: @Composable () -> Unit) {
    val language = I18n.language
    val configuration = LocalConfiguration.current
    val localized = remember(configuration, language) {
        val locale = Locale.forLanguageTag(language)
        // Android can restore the device locale on configuration changes.
        // CMP reads Locale.current in addition to LocalConfiguration.
        if (Locale.getDefault() != locale) setProcessLocale(language)
        Configuration(configuration).apply { setLocale(locale) }
    }
    CompositionLocalProvider(
        LocalLanguage provides language,
        LocalConfiguration provides localized,
        content = content
    )
}
