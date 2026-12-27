package dev.mochiplay.app

import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.mochiplay.i18n.*
import kotlinx.collections.immutable.toImmutableList
import org.jetbrains.compose.resources.stringResource
import ui.feice.mochi.list.MochiListPickerRow
import ui.feice.mochi.theme.MochiTheme

internal expect fun systemLanguageTag(): String

internal fun Preferences.languageOverride(): String? = get("language")?.takeIf { it in I18n.languages }

suspend fun prepareLanguage(dir: String) {
    // Capture the host locale before the resource environment overrides the process locale.
    val system = systemLanguageTag()
    I18n.useLanguage(Preferences(dir).languageOverride() ?: I18n.match(system))
}

fun musicFolderLabel() = text(Res.string.music_folder)

@Composable
fun LanguageMenu(store: AppStore) {
    val languages = buildMap<String?, String> {
        put(null, stringResource(Res.string.app_system))
        putAll(I18n.languages)
    }
    PreferenceMenu(stringResource(Res.string.language), store.languageOverride, languages, "language", store::changeLanguage)
}

@Composable
internal fun <T> PreferenceMenu(label: String, value: T, options: Map<T, String>, icon: String? = null, select: (T) -> Unit) {
    val keys = options.keys.toList()
    MochiListPickerRow(
        title = label,
        options = options.values.toImmutableList(),
        selectedIndex = keys.indexOf(value),
        onSelect = { index -> if (keys[index] != value) select(keys[index]) },
        modifier = Modifier.heightIn(min = 50.dp),
        leading = icon?.let { name -> { Glyph(name, tint = MochiTheme.colorScheme.primary) } }
    )
}
