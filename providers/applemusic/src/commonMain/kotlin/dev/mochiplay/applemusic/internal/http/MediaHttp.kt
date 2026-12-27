package dev.mochiplay.applemusic.internal.http

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import kotlin.time.Instant

private val months = "jan feb mar apr may jun jul aug sep oct nov dec".split(' ')
private val httpDate = Regex("""(?:[A-Za-z]+,?\s+)?(\d{1,2})[- ]([A-Za-z]{3})[- ](\d{2}|\d{4})\s+(\d\d:\d\d:\d\d)\s+(?:GMT|UTC)""", RegexOption.IGNORE_CASE)
private val asctime = Regex("""[A-Za-z]{3}\s+([A-Za-z]{3})\s+(\d{1,2})\s+(\d\d:\d\d:\d\d)\s+(\d{4})""")
internal fun httpDateMillis(text: String): Long? {
    val match = httpDate.matchEntire(text)
    val (day, month, year, time) = if (match != null) match.destructured.toList() else {
        val (m, d, t, y) = asctime.matchEntire(text)?.destructured ?: return null
        listOf(d, m, y, t)
    }
    val y = if (year.length == 4) year else (if (year.toInt() >= 70) "19" else "20") + year
    val m = (months.indexOf(month.lowercase()) + 1).toString().padStart(2, '0')
    return Instant.parseOrNull("$y-$m-${day.padStart(2, '0')}T${time}Z")?.toEpochMilliseconds()
}

fun retryAfterMs(header: String?, nowMs: Long = Clock.System.now().toEpochMilliseconds()): Long? {
    val value = header?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (value.all { it in '0'..'9' }) return (value.toLongOrNull() ?: Long.MAX_VALUE).coerceAtMost(Long.MAX_VALUE / 1000) * 1000
    return httpDateMillis(value)?.let { (it - nowMs).coerceAtLeast(0) }
}

object MediaHttp {
    fun failure(response: AmResponse): AmHttpException {
        val code = response.statusCode
        val retry = retryAfterMs(response.header("Retry-After"))?.let { it / 1000 + if (it % 1000 == 0L) 0 else 1 } ?: if (code == 429) 1L else null
        return AmHttpException(code, redactUrl(response.url), "HTTP $code", retry, code in 400..499 && code != 408 && code != 429)
    }
    fun cooldown(error: Throwable): AmHttpException? = generateSequence(error) { it.cause }.filterIsInstance<AmHttpException>()
        .firstOrNull { it.statusCode == 429 || (it.retryAfterSeconds ?: 0) > 0 }

    suspend fun playlist(client: AmHttpClient, url: String, headers: Map<String, String> = emptyMap(),
                         limit: Long = 4L shl 20): String = withContext(Dispatchers.Default) {
        require(limit in 0L until Int.MAX_VALUE.toLong())
        val response = client.executeStream(AmRequest(url = url, headers = headers, options = currentRequestOptions()))
        try {
            if (response.statusCode != 200) throw failure(response)
            val read = response.readChunk
            if (read == null) {
                require(response.body.size <= limit) { "Playlist exceeds $limit bytes" }
                return@withContext response.bodyString()
            }
            val max = limit.toInt() + 1
            var bytes = ByteArray(minOf(max, 8192))
            var used = 0
            while (used < max) {
                ensureActive()
                if (used == bytes.size) bytes = bytes.copyOf(minOf(max.toLong(), used * 2L).toInt())
                val n = read(bytes, used, bytes.size - used)
                if (n < 0) break
                check(n > 0) { "Empty stream read" }
                used += n
            }
            require(used <= limit) { "Playlist exceeds $limit bytes" }
            bytes.decodeToString(0, used)
        } finally { response.close() }
    }
}
