package dev.mochiplay.applemusic.internal.platform

import com.ionspin.kotlin.bignum.integer.BigInteger
import com.ionspin.kotlin.bignum.integer.Sign

typealias AmBigInt = BigInteger

fun amBigIntPositive(bytes: ByteArray): AmBigInt {
    if (bytes.isEmpty()) return BigInteger.ZERO
    return BigInteger.fromByteArray(bytes, Sign.POSITIVE)
}

fun amBigIntFromHex(hex: String): AmBigInt = BigInteger.parseString(hex.trim(), 16)

fun amBigIntFromString(value: String, radix: Int = 10): AmBigInt = BigInteger.parseString(value.trim(), radix)

fun amBigIntOf(value: Long): AmBigInt = BigInteger.fromLong(value)

fun amBigIntOf(value: Int): AmBigInt = BigInteger.fromInt(value)

fun amBigIntToUnsignedBytes(value: AmBigInt): ByteArray {
    if (value.isZero()) return byteArrayOf(0)
    val raw = value.toByteArray()
    // ionspin bignum toByteArray() returns signed two's complement big-endian or magnitude?
    // Trim any leading 0x00 sign byte when positive.
    return if (raw.size > 1 && raw[0] == 0.toByte()) raw.copyOfRange(1, raw.size) else raw
}

fun amBigIntToFixed(value: AmBigInt, length: Int): ByteArray {
    require(!value.isNegative) { "negative integer" }
    val raw = amBigIntToUnsignedBytes(value)
    require(raw.size <= length) { "integer does not fit in $length bytes" }
    val out = ByteArray(length)
    raw.copyInto(out, length - raw.size)
    return out
}

/** Modular exponentiation: base^exp mod modulus (all non-negative, modulus > 0). */
fun amBigIntModPow(base: AmBigInt, exponent: AmBigInt, modulus: AmBigInt): AmBigInt {
    require(modulus > BigInteger.ZERO) { "modulus must be positive" }
    if (modulus == BigInteger.ONE) return BigInteger.ZERO
    var result = BigInteger.ONE
    var b = base.mod(modulus)
    var e = exponent
    while (e > BigInteger.ZERO) {
        if (e.bitAt(0)) {
            result = (result * b).mod(modulus)
        }
        e = e.shr(1)
        if (e > BigInteger.ZERO) {
            b = (b * b).mod(modulus)
        }
    }
    return result
}

/** Modular inverse using extended Euclidean algorithm: a^-1 mod m. */
fun amBigIntModInverse(a: AmBigInt, m: AmBigInt): AmBigInt {
    require(m > BigInteger.ZERO) { "modulus must be positive" }
    var t = BigInteger.ZERO
    var newT = BigInteger.ONE
    var r = m
    var newR = a.mod(m)
    while (!newR.isZero()) {
        val q = r / newR
        val tmpT = t - q * newT
        t = newT
        newT = tmpT
        val tmpR = r - q * newR
        r = newR
        newR = tmpR
    }
    if (r != BigInteger.ONE) throw ArithmeticException("BigInteger not invertible")
    return if (t.isNegative) t + m else t
}

fun amBigIntBitLength(value: AmBigInt): Int {
    if (value.isZero()) return 0
    return value.abs().bitLength()
}

fun amBigIntLow64(value: AmBigInt?): ULong {
    if (value == null || value.isZero()) return 0uL
    val bytes = value.toByteArray()
    var r = 0uL
    val start = maxOf(0, bytes.size - 8)
    for (i in start until bytes.size) {
        r = (r shl 8) or (bytes[i].toULong() and 0xFFuL)
    }
    return r
}
