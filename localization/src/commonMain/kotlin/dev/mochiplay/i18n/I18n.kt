package dev.mochiplay.i18n

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.getSystemResourceEnvironment

object I18n {
    val languages: Map<String, String> = languageNames
    val language: String get() = current?.tag ?: "en"

    private class Catalog(val tag: String, val strings: Map<StringResource, String>)
    private var current by mutableStateOf<Catalog?>(null)
    private val switch = Mutex()

    /** Match BCP 47 or JVM locale identifiers against installed resource folders. */
    fun match(tag: String): String {
        val parts = tag.trim().replace('_', '-').lowercase().split('-').takeWhile { it.length > 1 }
        val base = parts.firstOrNull() ?: return "en"
        val script = parts.drop(1).firstOrNull { it.length == 4 }
        val region = parts.drop(1).firstOrNull { it.length == 2 || it.length == 3 && it.all(Char::isDigit) }
        fun available(candidate: String) = languages.keys.firstOrNull { it.equals(candidate, ignoreCase = true) }
        available(parts.joinToString("-"))?.let { return it }
        if (base == "zh") {
            val preferred = when {
                script == "hans" -> "zh-CN"
                region == "hk" || region == "mo" -> "zh-HK"
                region == "tw" || script == "hant" -> "zh-TW"
                else -> "zh-CN"
            }
            available(preferred)?.let { return it }
        }
        if (script != null) available("$base-$script")?.let { return it }
        if (region != null) available("$base-$region")?.let { return it }
        return available(base) ?: languages.keys.firstOrNull { it.startsWith("$base-") } ?: "en"
    }

    /** Await at startup, before constructing objects that read localized text. */
    suspend fun useLanguage(tag: String) = switch.withLock {
        val target = match(tag)
        if (current?.tag == target) {
            setProcessLocale(target)
            return@withLock
        }
        // CMP's public environment factory reads the process locale. Keep the
        // previous environment visible while loading the new catalog off-UI.
        val previous = setProcessLocale(target)
        val environment = try {
            getSystemResourceEnvironment()
        } finally {
            setProcessLocale(previous)
        }
        val strings = withContext(Dispatchers.Default) {
            Res.allStringResources.values.associateWith { getString(environment, it) }
        }
        setProcessLocale(target)
        current = Catalog(target, strings)
    }

    internal fun read(resource: StringResource): String = checkNotNull(current) {
        "I18n.useLanguage() must finish before reading ${resource.key}"
    }.strings.getValue(resource)
}

// Same numbered substitutions as Compose's stringResource, including repeated
// references. Values inserted by callers are never interpreted as format strings.
private val argument = Regex("""%([1-9][0-9]*)\$[ds]""")

fun text(resource: StringResource, vararg args: Any?): String {
    val value = I18n.read(resource)
    if (args.isEmpty()) return value
    return argument.replace(value) { match -> args[match.groupValues[1].toInt() - 1].toString() }
}

internal expect fun setProcessLocale(tag: String): String

@Composable
expect fun ProvideLanguage(content: @Composable () -> Unit)
