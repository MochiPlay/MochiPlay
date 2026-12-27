package dev.mochiplay.applemusic.internal.platform

import kotlin.math.abs

fun amAsciiLower(s: String): String = s.lowercase()

fun amAsciiUpper(s: String): String = s.uppercase()

fun amAsciiBytes(s: String): ByteArray = ByteArray(s.length) { s[it].code.toByte() }

fun amLatin1String(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): String {
    val chars = CharArray(length) { i -> (bytes[offset + i].toInt() and 0xFF).toChar() }
    return chars.concatToString()
}

fun amHex(value: Int, pad: Int = 0): String {
    val raw = value.toUInt().toString(16)
    return if (pad > raw.length) raw.padStart(pad, '0') else raw
}

fun amHex(value: Long, pad: Int = 0): String {
    val raw = value.toULong().toString(16)
    return if (pad > raw.length) raw.padStart(pad, '0') else raw
}

fun amHexUpper(value: Int, pad: Int = 0): String = amHex(value, pad).uppercase()

fun amLogError(message: String) {
    amStderrPrintln(message)
}

fun amIsSpaceChar(ch: Char): Boolean =
    ch == ' ' || ch == '\u00A0' || ch == '\u1680' || ch in '\u2000'..'\u200A' ||
        ch == '\u202F' || ch == '\u205F' || ch == '\u3000'

/** Strict UTF-8 decoding; throws [IllegalArgumentException] on malformed input. */
fun amDecodeUtf8Strict(bytes: ByteArray): String = bytes.decodeToString(throwOnInvalidSequence = true)

/** Format a Double similarly to Go's `encoding/json` float formatting. */
fun amFormatGoFloatJson(value: Double): String {
    if (!value.isFinite()) throw IllegalArgumentException("account: non-finite JSON number")
    if (value == 0.0) return if (1.0 / value < 0.0) "-0" else "0"
    val absVal = abs(value)
    if (absVal < 1e21 && absVal >= 1e-6) {
        val raw = value.toString()
        val expIdx = raw.indexOfFirst { it == 'e' || it == 'E' }
        val plain = if (expIdx < 0) raw else expandScientific(raw)
        return trimTrailingFractionZeros(plain)
    }
    return value.toString().replace("E", "e").replace("e+0", "e+").replace("e-0", "e-")
}

private fun expandScientific(raw: String): String {
    val neg = raw.startsWith('-')
    val unsigned = if (neg) raw.substring(1) else raw
    val expIdx = unsigned.indexOfFirst { it == 'e' || it == 'E' }
    val mantissa = unsigned.substring(0, expIdx)
    val exp = unsigned.substring(expIdx + 1).toInt()
    val dotIdx = mantissa.indexOf('.')
    val digits = if (dotIdx < 0) mantissa else mantissa.removeRange(dotIdx, dotIdx + 1)
    val fracLen = if (dotIdx < 0) 0 else mantissa.length - dotIdx - 1
    val pointPos = digits.length - fracLen + exp
    val body = when {
        pointPos <= 0 -> "0." + "0".repeat(-pointPos) + digits
        pointPos >= digits.length -> digits + "0".repeat(pointPos - digits.length)
        else -> digits.substring(0, pointPos) + "." + digits.substring(pointPos)
    }
    return if (neg) "-$body" else body
}

private fun trimTrailingFractionZeros(plain: String): String {
    val dot = plain.indexOf('.')
    if (dot < 0) return plain
    var end = plain.length
    while (end > dot + 1 && plain[end - 1] == '0') end--
    return if (end == dot + 1) plain.substring(0, dot) else plain.substring(0, end)
}
