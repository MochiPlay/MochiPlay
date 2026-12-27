package dev.mochiplay.applemusic.account

import kotlin.concurrent.Volatile
import kotlin.time.Clock
import kotlin.time.Instant

internal fun nowMillis(): Long = Clock.System.now().toEpochMilliseconds()

private val authoritativeHosts = setOf(
    "play.itunes.apple.com", "buy.itunes.apple.com", "init.itunes.apple.com", "auth.itunes.apple.com",
    "gsa.apple.com", "gsas.apple.com", "gsd.apple.com", "idmsa.apple.com", "setup.icloud.com",
)
private val podHost = Regex("""p[0-9]+-(buy|play|auth)\.itunes\.apple\.com""")
private val authority = Regex("""^https://([a-z0-9.-]+)(?::443)?(?:[/?#]|$)""", RegexOption.IGNORE_CASE)

fun isClockAuthoritativeResponse(rawUrl: String, headers: Map<String, List<String>> = emptyMap()): Boolean {
    val host = authority.find(rawUrl.trim())?.groupValues?.get(1)?.lowercase() ?: return false
    if (host !in authoritativeHosts && !podHost.matches(host)) return false
    return headers.none { (name, values) ->
        when (name.lowercase()) {
            "age" -> values.any { (it.trim().toDoubleOrNull() ?: 0.0) > 0 }
            "x-cache", "x-cache-lookup" -> values.any { it.contains("hit", ignoreCase = true) }
            else -> false
        }
    }
}

private val httpDate = Regex("""[A-Z][a-z]{2}, (\d{2}) ([A-Z][a-z]{2}) (\d{4}) (\d{2}:\d{2}:\d{2}) GMT""")
private val months = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

class StoreClock(private val localNow: () -> Long = ::nowMillis) {
    @Volatile
    var clockOffsetMs: Long = 0
        private set

    fun serverNowMs(): Long = localNow() + clockOffsetMs

    fun syncClockFromResponse(url: String, headers: Map<String, List<String>>): Boolean {
        if (!isClockAuthoritativeResponse(url, headers)) return false
        val date = headers.entries.firstOrNull { it.key.equals("Date", true) }?.value?.singleOrNull() ?: return false
        val (day, month, year, time) = httpDate.matchEntire(date.trim())?.destructured ?: return false
        val number = (months.indexOf(month) + 1).toString().padStart(2, '0')
        val serverTime = try {
            Instant.parse("$year-$number-${day}T${time}Z").toEpochMilliseconds()
        } catch (_: IllegalArgumentException) {
            return false
        }
        clockOffsetMs = serverTime - localNow()
        return true
    }
}
