package dev.mochiplay.applemusic.internal.http

object HttpRange {
    /** A null start denotes a suffix length, a null end denotes an open-ended range. */
    data class Range(val start: Long?, val end: Long?) {
        init {
            require(if (start == null) end != null && end > 0 else start >= 0 && (end == null || end >= start))
        }
        fun format() = "bytes=${start ?: ""}-${end ?: ""}"
    }
    data class ContentRange(val start: Long?, val end: Long?, val total: Long?)
    private val range = Regex("([0-9]*)-([0-9]*)")
    private val content = Regex("bytes +([0-9]+-[0-9]+|\\*)/([0-9]+|\\*)", RegexOption.IGNORE_CASE)
    private fun spec(value: String): Range {
        val (a, b) = requireNotNull(range.matchEntire(value)) { "Invalid byte range" }.destructured
        return Range(a.takeIf { it.isNotEmpty() }?.toLong(), b.takeIf { it.isNotEmpty() }?.toLong())
    }
    fun parse(header: String): Range {
        val value = header.trim()
        require(value.startsWith("bytes=", true))
        return spec(value.drop(6))
    }
    fun format(offset: Long, length: Long): String {
        require(offset >= 0 && length > 0 && offset <= Long.MAX_VALUE - length)
        return Range(offset, offset + length - 1).format()
    }
    fun parseContentRange(header: String): ContentRange {
        val (bounds, size) = requireNotNull(content.matchEntire(header.trim())) { "Invalid Content-Range" }.destructured
        val total = size.takeUnless { it == "*" }?.toLong()
        if (bounds == "*") return ContentRange(null, null, requireNotNull(total))
        val r = spec(bounds)
        require(total == null || total > requireNotNull(r.end))
        return ContentRange(r.start, r.end, total)
    }
    fun validate(header: String, offset: Long, length: Long) {
        require(offset >= 0 && length > 0 && offset <= Long.MAX_VALUE - length)
        val actual = parseContentRange(header)
        require(actual.start == offset && actual.end == offset + length - 1) { "Unexpected Content-Range" }
    }
}
