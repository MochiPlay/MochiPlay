package dev.mochiplay.nativeui

import kotlin.math.PI
import kotlin.math.ulp

internal fun floatUlp(value: Float) = value.ulp

internal fun radians(degrees: Double) = degrees * (PI / 180.0)
internal fun degrees(radians: Double) = radians * (180.0 / PI)
internal fun utf16Length(codePoint: Int) = if (codePoint > 0xffff) 2 else 1

internal fun CharSequence.scalarAt(index: Int): Int {
    val high = this[index]
    if (!high.isHighSurrogate() || index + 1 >= length) return high.code
    val low = this[index + 1]
    if (!low.isLowSurrogate()) return high.code
    return 0x10000 + ((high.code - 0xd800) shl 10) + (low.code - 0xdc00)
}
