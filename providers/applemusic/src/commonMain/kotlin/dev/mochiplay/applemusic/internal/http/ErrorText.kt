package dev.mochiplay.applemusic.internal.http

object ErrorText {
    private val links = Regex("""(?:https?|skd)://[^\s"<>]*""", RegexOption.IGNORE_CASE)
    private val headers = Regex("""(?:authorization|cookie|music-user-token|proxy-authorization)\s*:[^\r\n]*""", RegexOption.IGNORE_CASE)
    fun message(text: String): String = headers.replace(links.replace(text, "<URL>"), "<REDACTED>")
    fun media(error: Throwable): Throwable {
        if (isCancellation(error)) return error
        val raw = error.message ?: return error
        val safe = message(raw)
        return if (raw == safe) error else RuntimeException(safe, error)
    }
}

fun redactUrl(url: String): String = if (url.isEmpty()) "" else "<URL>"
