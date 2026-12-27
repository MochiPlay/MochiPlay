package dev.mochiplay.applemusic.fairplay

import dev.mochiplay.applemusic.internal.platform.amCurrentTimeMillis

// MT19937 movieId generator (port of movieid.go).

private const val mtN = 624
private const val mtM = 397
private val mtMatrixA: Int = 0x9908B0DF.toInt()
private val mtUpperMask: Int = 0x80000000.toInt()
private const val mtLowerMask = 0x7FFFFFFF
private const val mtInitMult = 0x6C078965
private const val movieIDXor = 0x47

internal class MovieIDGenerator(mt: IntArray, var mti: Int = 0) {
    val mt: IntArray = mt

    /** Returns the next 64-bit movieId (8 big-endian non-zero bytes). */
    fun NextMovieID(): Long {
        val out = ByteArray(8)
        var pos = 7
        while (pos >= 0) {
            mtTwist(mt)
            if (mti >= mtN) mti = 0
            val w = mtTemper(mt[mti])
            mti++
            var shift = 0
            while (shift < 32) {
                val b = ((w ushr shift) and 0xFF) xor movieIDXor
                if (b != 0) {
                    out[pos] = b.toByte()
                    pos--
                    if (pos < 0) break
                }
                shift += 8
            }
        }
        return getU64BE(out, 0)
    }
}

internal fun mtInitState(seed: Int): IntArray {
    val mt = IntArray(mtN)
    mt[0] = seed
    for (i in 1 until mtN) {
        val prev = mt[i - 1]
        mt[i] = mtInitMult * (prev xor (prev ushr 30)) + i
    }
    return mt
}

internal fun mtTwist(mt: IntArray) {
    for (kk in 0 until mtN - mtM) {
        val y = (mt[kk] and mtUpperMask) or (mt[kk + 1] and mtLowerMask)
        val mag = if (y and 1 != 0) mtMatrixA else 0
        mt[kk] = mt[kk + mtM] xor (y ushr 1) xor mag
    }
    for (kk in mtN - mtM until mtN - 1) {
        val y = (mt[kk] and mtUpperMask) or (mt[kk + 1] and mtLowerMask)
        val mag = if (y and 1 != 0) mtMatrixA else 0
        mt[kk] = mt[kk - (mtN - mtM)] xor (y ushr 1) xor mag
    }
    val y = (mt[mtN - 1] and mtUpperMask) or (mt[0] and mtLowerMask)
    val mag = if (y and 1 != 0) mtMatrixA else 0
    mt[mtN - 1] = mt[mtM - 1] xor (y ushr 1) xor mag
}

internal fun mtTemper(y0: Int): Int {
    var y = y0
    y = y xor (y ushr 11)
    y = y xor ((y shl 7) and 0x9D2C5680.toInt())
    y = y xor ((y shl 15) and 0xEFC60000.toInt())
    y = y xor (y ushr 18)
    return y
}

/** Mixes 3 arc4random words and 2 (sec, usec) pairs into a 32-bit seed. */
internal fun mixEntropySeed(arc4: IntArray, gtod: Array<LongArray>): Int {
    var acc = 0x811C9DC5.toInt()
    val words = intArrayOf(
        arc4[0], arc4[1], arc4[2],
        gtod[0][0].toInt(), (gtod[0][0] ushr 32).toInt(), gtod[0][1].toInt(),
        gtod[1][0].toInt(), (gtod[1][0] ushr 32).toInt(), gtod[1][1].toInt(),
    )
    for (idx in words.indices) {
        acc = acc xor (words[idx] + idx * 0x9E3779B9.toInt())
        acc = acc * mtInitMult + 1
    }
    return acc
}

internal fun newMovieIDGeneratorSeeded(seed: Int): MovieIDGenerator =
    MovieIDGenerator(mtInitState(seed))

internal fun newMovieIDGenerator(): MovieIDGenerator {
    val raw = fillRandom(null, 12)
    val arc4 = intArrayOf(getU32LE(raw, 0), getU32LE(raw, 4), getU32LE(raw, 8))
    val ms0 = amCurrentTimeMillis()
    val ms1 = amCurrentTimeMillis()
    val gtod = arrayOf(
        longArrayOf(ms0 / 1000L, (ms0 % 1000L) * 1000L),
        longArrayOf(ms1 / 1000L, (ms1 % 1000L) * 1000L),
    )
    return newMovieIDGeneratorSeeded(mixEntropySeed(arc4, gtod))
}

/** Returns a freshly generated valid 64-bit movieId. */
fun generateMovieID(): Long = newMovieIDGenerator().NextMovieID()

/** Returns a deterministic 64-bit movieId for seed. */
fun generateMovieIDSeeded(seed: Int): Long = newMovieIDGeneratorSeeded(seed).NextMovieID()

/** Reports whether movieID has no 0x00 bytes in its 8-byte big-endian encoding. */
fun isValidMovieID(movieID: Long): Boolean {
    val buf = ByteArray(8)
    putU64BE(buf, 0, movieID)
    for (b in buf) if (b.toInt() == 0) return false
    return true
}
