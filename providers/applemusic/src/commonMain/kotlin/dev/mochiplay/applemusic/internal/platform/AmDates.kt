package dev.mochiplay.applemusic.internal.platform

private val MONTH_NAMES = arrayOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
private val DAY_NAMES = arrayOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")
private val FULL_DAY_NAMES = arrayOf("Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday")

private fun isLeapYear(year: Int): Boolean =
    (year % 4 == 0 && year % 100 != 0) || (year % 400 == 0)

private fun daysInMonth(year: Int, month: Int): Int = when (month) {
    1, 3, 5, 7, 8, 10, 12 -> 31
    4, 6, 9, 11 -> 30
    2 -> if (isLeapYear(year)) 29 else 28
    else -> 0
}

/** Howard Hinnant's civil-from-days algorithm: days since 1970-01-01 -> (year, month 1..12, day 1..31, weekday 0=Sun..6=Sat). */
private fun civilFromDays(zIn: Long): IntArray {
    val z = zIn + 719468L
    val era = (if (z >= 0) z else z - 146096L) / 146097L
    val doe = (z - era * 146097L).toInt()
    val yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
    val y = yoe + era * 400L
    val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
    val mp = (5 * doy + 2) / 153
    val d = doy - (153 * mp + 2) / 5 + 1
    val m = mp + if (mp < 10) 3 else -9
    val year = (y + if (m <= 2) 1 else 0).toInt()
    val weekday = (((zIn + 4L) % 7L) + 7L).toInt() % 7
    return intArrayOf(year, m, d, weekday)
}

/** Howard Hinnant's days-from-civil algorithm: (year, month 1..12, day 1..31) -> days since 1970-01-01. */
private fun daysFromCivil(year: Int, month: Int, day: Int): Long {
    val y = year.toLong() - if (month <= 2) 1L else 0L
    val era = (if (y >= 0) y else y - 399L) / 400L
    val yoe = (y - era * 400L).toInt()
    val doy = (153 * (month + if (month > 2) -3 else 9) + 2) / 5 + day - 1
    val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
    return era * 146097L + doe - 719468L
}

private fun pad2(v: Int): String = if (v < 10) "0$v" else v.toString()
private fun pad4(v: Int): String = v.toString().padStart(4, '0')

/** Format epoch millis as `yyyy-MM-dd'T'HH:mm:ss'Z'` in UTC. */
fun amFormatIsoUtc(epochMs: Long): String {
    val totalSec = if (epochMs >= 0) epochMs / 1000L else (epochMs - 999L) / 1000L
    val days = if (totalSec >= 0) totalSec / 86400L else (totalSec - 86399L) / 86400L
    val secOfDay = (totalSec - days * 86400L).toInt()
    val hour = secOfDay / 3600
    val min = (secOfDay % 3600) / 60
    val sec = secOfDay % 60
    val c = civilFromDays(days)
    return "${pad4(c[0])}-${pad2(c[1])}-${pad2(c[2])}T${pad2(hour)}:${pad2(min)}:${pad2(sec)}Z"
}

private fun toEpochMs(year: Int, month: Int, day: Int, hour: Int, min: Int, sec: Int, ms: Int = 0, offsetSec: Int = 0): Long? {
    if (month !in 1..12) return null
    if (day !in 1..daysInMonth(year, month)) return null
    if (hour !in 0..23 || min !in 0..59 || sec !in 0..59 || ms !in 0..999) return null
    val days = daysFromCivil(year, month, day)
    val totalSec = days * 86400L + hour * 3600L + min * 60L + sec - offsetSec
    return totalSec * 1000L + ms
}

private fun monthIndex(name: String): Int {
    for (i in MONTH_NAMES.indices) {
        if (MONTH_NAMES[i].equals(name, ignoreCase = true)) return i + 1
    }
    return -1
}

private fun parseTzOffsetSec(tz: String): Int? {
    if (tz.equals("GMT", ignoreCase = true) || tz.equals("UTC", ignoreCase = true) || tz == "Z") return 0
    if (tz.length == 5 && (tz[0] == '+' || tz[0] == '-')) {
        val h = tz.substring(1, 3).toIntOrNull() ?: return null
        val m = tz.substring(3, 5).toIntOrNull() ?: return null
        if (h > 23 || m > 59) return null
        val sec = h * 3600 + m * 60
        return if (tz[0] == '-') -sec else sec
    }
    return null
}

private val RFC1123 = Regex("""^([A-Za-z]{3}), (\d{2}) ([A-Za-z]{3}) (\d{4}) (\d{2}):(\d{2}):(\d{2}) ([A-Za-z]{3}|[+-]\d{4})$""")
private val RFC850 = Regex("""^([A-Za-z]+), (\d{2})-([A-Za-z]{3})-(\d{2}) (\d{2}):(\d{2}):(\d{2}) (GMT|UTC)$""")
private val RFC1123_DASH = Regex("""^([A-Za-z]{3}), (\d{2})-([A-Za-z]{3})-(\d{4}) (\d{2}):(\d{2}):(\d{2}) (GMT|UTC)$""")
private val ANSIC = Regex("""^([A-Za-z]{3}) ([A-Za-z]{3}) {1,2}(\d{1,2}) (\d{2}):(\d{2}):(\d{2}) (\d{4})$""")
private val ISO8601_UTC = Regex("""^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2}):(\d{2})(?:\.(\d{3}))?Z$""")

private fun matchDayShort(name: String): Boolean = DAY_NAMES.any { it.equals(name, ignoreCase = true) }
private fun matchDayFull(name: String): Boolean = FULL_DAY_NAMES.any { it.equals(name, ignoreCase = true) }

/** RFC1123 / RFC850 / ANSIC -> epoch millis, null on failure. */
fun amParseHttpDateMs(raw: String): Long? {
    val text = raw.trim()
    if (text.isEmpty()) return null
    RFC1123.matchEntire(text)?.let { m ->
        if (!matchDayShort(m.groupValues[1])) return null
        val tz = m.groupValues[8]
        if (!tz.equals("GMT", ignoreCase = true) && !tz.equals("UTC", ignoreCase = true)) return null
        val mon = monthIndex(m.groupValues[3])
        return toEpochMs(
            m.groupValues[4].toInt(), mon, m.groupValues[2].toInt(),
            m.groupValues[5].toInt(), m.groupValues[6].toInt(), m.groupValues[7].toInt(),
        )
    }
    RFC850.matchEntire(text)?.let { m ->
        if (!matchDayFull(m.groupValues[1])) return null
        val yy = m.groupValues[4].toInt()
        val year = if (yy >= 70) 1900 + yy else 2000 + yy
        val mon = monthIndex(m.groupValues[3])
        return toEpochMs(
            year, mon, m.groupValues[2].toInt(),
            m.groupValues[5].toInt(), m.groupValues[6].toInt(), m.groupValues[7].toInt(),
        )
    }
    ANSIC.matchEntire(text)?.let { m ->
        if (!matchDayShort(m.groupValues[1])) return null
        val mon = monthIndex(m.groupValues[2])
        return toEpochMs(
            m.groupValues[7].toInt(), mon, m.groupValues[3].toInt(),
            m.groupValues[4].toInt(), m.groupValues[5].toInt(), m.groupValues[6].toInt(),
        )
    }
    return null
}

/** Loose cookie date parser supporting RFC1123, RFC850, ANSIC, ISO8601 UTC, dashed RFC1123, numeric tz offsets. */
fun amParseLooseDateMs(raw: String): Long? {
    val text = raw.trim()
    if (text.isEmpty()) return null
    amParseHttpDateMs(text)?.let { return it }
    RFC1123.matchEntire(text)?.let { m ->
        if (!matchDayShort(m.groupValues[1])) return null
        val offset = parseTzOffsetSec(m.groupValues[8]) ?: return null
        val mon = monthIndex(m.groupValues[3])
        return toEpochMs(
            m.groupValues[4].toInt(), mon, m.groupValues[2].toInt(),
            m.groupValues[5].toInt(), m.groupValues[6].toInt(), m.groupValues[7].toInt(),
            offsetSec = offset,
        )
    }
    RFC1123_DASH.matchEntire(text)?.let { m ->
        if (!matchDayShort(m.groupValues[1])) return null
        val mon = monthIndex(m.groupValues[3])
        return toEpochMs(
            m.groupValues[4].toInt(), mon, m.groupValues[2].toInt(),
            m.groupValues[5].toInt(), m.groupValues[6].toInt(), m.groupValues[7].toInt(),
        )
    }
    ISO8601_UTC.matchEntire(text)?.let { m ->
        val ms = m.groupValues[7].takeIf { it.isNotEmpty() }?.toInt() ?: 0
        return toEpochMs(
            m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt(),
            m.groupValues[4].toInt(), m.groupValues[5].toInt(), m.groupValues[6].toInt(),
            ms = ms,
        )
    }
    return null
}
