package dev.mochiplay.applemusic.internal.http

/** Syntactic checks for untrusted returned URLs. Use a host allowlist for untrusted DNS. */
object UrlValidator {
    private val authority = Regex("""(https?)://(\[[0-9a-f:]+]|[a-z0-9_.-]+)(?::([0-9]+))?(?:[/?#].*)?""", RegexOption.IGNORE_CASE)
    private val label = Regex("[a-z0-9](?:[a-z0-9_-]{0,61}[a-z0-9])?")
    private val internalNames = setOf("localhost", "internal", "local", "localdomain", "home.arpa", "metadata.goog")
    private val number = Regex("(?:[0-9]+|0x[0-9a-f]+)")

    fun host(url: String): String {
        require(url.none { it.isWhitespace() || it.isISOControl() || it == '\\' }) { "Invalid URL characters" }
        val (_, name, port) = requireNotNull(authority.matchEntire(url)) { "Invalid HTTP URL" }.destructured
        require(name.all { it.code in 33..126 } && (!name.startsWith('[') || ':' in name)) { "Invalid host" }
        require(port.isEmpty() || (port.toIntOrNull() ?: 0) in 1..65535) { "Invalid port" }
        return name.removeSurrounding("[", "]").lowercase()
    }

    fun isAllowedHost(host: String, allowedHosts: Set<String>): Boolean {
        val name = host.lowercase().removeSuffix(".")
        return allowedHosts.any {
            val entry = it.lowercase().removeSuffix(".")
            if (entry.startsWith("*.")) name.endsWith(entry.drop(1)) else name == entry
        }
    }

    fun validate(url: String, allowLoopback: Boolean = false, allowedHosts: Set<String> = emptySet()): String {
        val raw = host(url)
        val name = raw.removeSuffix(".")
        require(allowedHosts.isEmpty() || isAllowedHost(name, allowedHosts)) { "Host not allowed" }
        if (allowLoopback && raw in setOf("localhost", "::1", "127.0.0.1")) return url
        if (':' in name) {
            require(publicV6(name)) { "Invalid or non-public IPv6 address" }
            return url
        }
        val labels = name.split('.')
        require(name.length <= 253 && labels.size >= 2 && labels.all { label.matches(it) }) { "Invalid hostname" }
        if (labels.all { number.matches(it) }) {
            require(raw == name && labels.size == 4 && labels.all { (it.toIntOrNull() ?: -1) in 0..255 && it.toInt().toString() == it })
            val (a, b, c) = labels.map { it.toInt() }
            require(a !in setOf(0, 10, 127) && a < 224 && !(a == 100 && b in 64..127) &&
                !(a == 169 && b == 254) && !(a == 172 && b in 16..31) &&
                !(a == 192 && (b == 168 || b == 0 && c in setOf(0, 2))) &&
                !(a == 198 && (b in 18..19 || b == 51 && c == 100)) && !(a == 203 && b == 0 && c == 113)) {
                "Non-public IPv4 address"
            }
        } else {
            require(!labels.last().all { it.isDigit() } && internalNames.none { name == it || name.endsWith(".$it") }) { "Internal hostname" }
        }
        return url
    }

    private fun publicV6(host: String): Boolean {
        val sides = host.split("::")
        if (sides.size > 2) return false
        val groups = sides.map { if (it.isEmpty()) emptyList() else it.split(':') }
        val n = groups.sumOf { it.size }
        if ((groups.size == 1 && n != 8) || (groups.size == 2 && n >= 8)) return false
        if (groups.flatten().any { it.length !in 1..4 || it.toIntOrNull(16) == null }) return false
        val words = (groups.first() + List(8 - n) { "0" } + groups.getOrNull(1).orEmpty()).map { it.toInt(16) }
        val (a, b, c) = words
        return a in 0x2000..0x3fff && a != 0x2002 && !(a == 0x2001 &&
            (b == 0 || b == 2 && c == 0 || b in 0x10..0x2f || b == 0xdb8))
    }

    fun validateRedirect(from: String, to: String, allowLoopback: Boolean = false, allowedHosts: Set<String> = emptySet()): String {
        require(!from.startsWith("https:", true) || to.startsWith("https:", true)) { "HTTPS downgrade rejected" }
        return validate(to, allowLoopback, allowedHosts)
    }
}
