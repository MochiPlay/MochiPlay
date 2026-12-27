package dev.mochiplay.applemusic.internal.http

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlin.time.Clock

class CookieJar(private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() }) {
    data class Cookie(val name: String, val value: String, val domain: String, val path: String = "/",
                      val hostOnly: Boolean = true, val secure: Boolean = false, val expiresAtMs: Long? = null,
                      val httpOnly: Boolean = false) {
        override fun toString() = "Cookie($name=<redacted>)"
        internal fun expired(time: Long) = expiresAtMs != null && time >= expiresAtMs
        internal fun sameKey(other: Cookie) = name == other.name && domain == other.domain && path == other.path
    }
    private val cookies = MutableStateFlow<List<Cookie>>(emptyList())
    private val token = Regex("[a-zA-Z0-9!#$%&'*+.^_`|~-]+")
    private fun path(url: String) = "/" + url.substringAfter("://").substringBefore('?').substringBefore('#').substringAfter('/', "")
    private fun valid(cookie: Cookie): Boolean = cookie.name.matches(token) && cookie.value.all { it.code in 33..126 && it != ';' } &&
        cookie.path.startsWith('/') && cookie.domain.isNotBlank() && cookie.domain.none { it.isWhitespace() || it in "/@;" } &&
        (!cookie.name.startsWith("__Secure-") || cookie.secure) &&
        (!cookie.name.startsWith("__Host-") || cookie.secure && cookie.hostOnly && cookie.path == "/")

    fun store(url: String, setCookie: String) {
        val host = UrlValidator.host(url).removeSuffix(".")
        val https = url.startsWith("https:", true)
        if (setCookie.length > 4096 || setCookie.any { it == '\r' || it == '\n' }) return
        val parts = setCookie.split(';').map { it.trim() }
        val pair = parts.first()
        if ('=' !in pair) return
        val attrs = parts.drop(1).associate { it.substringBefore('=').trim().lowercase() to it.substringAfter('=', "").trim() }
        val domain = attrs["domain"]?.lowercase()?.removePrefix(".") ?: host
        if (domain != host && (!host.endsWith(".$domain") || host.last().isDigit() || ':' in host)) return
        // No platform public-suffix database in common code. Reject broad registry cookies.
        if ("domain" in attrs && ('.' !in domain || domain.endsWith('.') ||
                domain.count { it == '.' } == 1 && domain.substringAfter('.').length == 2 && domain.substringBefore('.').length <= 3)) return
        val defaultPath = path(url).substringBeforeLast('/').ifEmpty { "/" }
        val path = attrs["path"]?.takeIf { it.startsWith('/') } ?: defaultPath
        val time = now()
        val age = attrs["max-age"]?.toLongOrNull()
        val expires = when {
            age == null -> attrs["expires"]?.let(::httpDateMillis)
            age <= 0 -> time
            else -> time + age.coerceAtMost((Long.MAX_VALUE - time) / 1000) * 1000
        }
        val cookie = Cookie(pair.substringBefore('=').trim(), pair.substringAfter('=').trim(), domain, path,
            "domain" !in attrs, "secure" in attrs, expires, "httponly" in attrs)
        if (!valid(cookie) || cookie.secure && !https || cookie.name.startsWith("__Host-") && attrs["path"] != "/") return
        cookies.update { old ->
            if (!https && old.any { it.secure && it.sameKey(cookie) }) old else merge(old, cookie, time)
        }
    }

    private fun merge(old: List<Cookie>, cookie: Cookie, time: Long): List<Cookie> {
        val next = old.filterNot { it.expired(time) }.toMutableList()
        val i = next.indexOfFirst { it.sameKey(cookie) }
        if (cookie.expired(time)) {
            if (i >= 0) next.removeAt(i)
        } else if (i >= 0) next[i] = cookie else next.add(cookie)
        return next.takeLast(3000)
    }

    fun header(url: String): String {
        val host = UrlValidator.host(url).removeSuffix(".")
        val path = path(url)
        return export().filter {
            (host == it.domain || !it.hostOnly && host.endsWith(".${it.domain}")) &&
                (!it.secure || url.startsWith("https:", true)) &&
                (path == it.path || path.startsWith(it.path) && (it.path.endsWith('/') || path.getOrNull(it.path.length) == '/'))
        }.sortedByDescending { it.path.length }.joinToString("; ") { "${it.name}=${it.value}" }
    }
    fun export(): List<Cookie> = cookies.value.filterNot { it.expired(now()) }
    fun importCookies(saved: Collection<Cookie>) {
        val time = now()
        require(saved.all { valid(it) && (it.hostOnly || '.' in it.domain) })
        cookies.update { old -> saved.fold(old) { list, cookie -> merge(list, cookie, time) } }
    }
    fun clear() { cookies.value = emptyList() }
}
