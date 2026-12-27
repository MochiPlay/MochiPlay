package dev.mochiplay.applemusic.playready

import dev.mochiplay.applemusic.internal.crypto.AmCrypto
import java.math.BigInteger
import java.security.MessageDigest

internal const val PRD_SCALAR_SIZE = 96
internal const val P256_COORD_SIZE = 32
internal const val P256_POINT_SIZE = 64

private val P256_P = BigInteger("ffffffff00000001000000000000000000000000ffffffffffffffffffffffff", 16)
private val P256_N = BigInteger("ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551", 16)
private val P256_B = BigInteger("5ac635d8aa3a93e7b3ebbd55769886bc651d06b0cc53b0f63bce3c3e27d2604b", 16)
private val P256_GX = BigInteger("6b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c296", 16)
private val P256_GY = BigInteger("4fe342e2fe1a7f9b8ee7eb4a7c0f9e162bce33576b315ececbb6406837bf51f5", 16)
private val P256_THREE = BigInteger.valueOf(3)
private val P256_SQRT_EXP = P256_P.add(BigInteger.ONE).shiftRight(2)

private fun isP256Point(x: BigInteger, y: BigInteger): Boolean {
    if (x.signum() < 0 || x >= P256_P || y.signum() < 0 || y >= P256_P) return false
    val lhs = y.multiply(y).mod(P256_P)
    val rhs = x.multiply(x).multiply(x).subtract(P256_THREE.multiply(x)).add(P256_B).mod(P256_P)
    return lhs == rhs
}

/**
 * An affine NIST P-256 public point. Construction validates that the point
 * lies on the curve and its coordinates are in range.
 */
class P256PublicKey(val x: BigInteger, val y: BigInteger) {
    init {
        require(isP256Point(x, y)) { "playready: P-256 point is not on curve" }
    }

    /** 64-byte big-endian `X || Y` encoding. */
    fun encode(): ByteArray = encodeP256Point(this)

    override fun equals(other: Any?): Boolean = other is P256PublicKey && x == other.x && y == other.y

    override fun hashCode(): Int = 31 * x.hashCode() + y.hashCode()

    override fun toString(): String = "P256PublicKey(${x.toString(16)}, ${y.toString(16)})"

    companion object {
        fun decode(raw: ByteArray): P256PublicKey = decodeP256Point(raw)
    }
}

internal class P256Point(val x: BigInteger, val y: BigInteger)

class P256PrivateKey internal constructor(val d: BigInteger, val public: P256PublicKey)

internal fun p256Point(pub: P256PublicKey): P256Point = P256Point(pub.x, pub.y)

private fun p256Double(a: P256Point): P256Point? {
    if (a.y.signum() == 0) return null
    // lambda = (3*x^2 - 3) / (2*y) because a = -3 for P-256
    val numerator = P256_THREE.multiply(a.x.multiply(a.x).mod(P256_P)).subtract(P256_THREE).mod(P256_P)
    val denominator = a.y.shiftLeft(1).mod(P256_P)
    val lambda = numerator.multiply(denominator.modInverse(P256_P)).mod(P256_P)
    val x3 = lambda.multiply(lambda).subtract(a.x.shiftLeft(1)).mod(P256_P)
    val y3 = lambda.multiply(a.x.subtract(x3)).subtract(a.y).mod(P256_P)
    return P256Point(x3, y3)
}

private fun p256Add(a: P256Point?, b: P256Point?): P256Point? {
    if (a == null) return b
    if (b == null) return a
    if (a.x == b.x) {
        if (a.y.add(b.y).mod(P256_P).signum() == 0) return null
        return p256Double(a)
    }
    val lambda = b.y.subtract(a.y).mod(P256_P)
        .multiply(b.x.subtract(a.x).mod(P256_P).modInverse(P256_P)).mod(P256_P)
    val x3 = lambda.multiply(lambda).subtract(a.x).subtract(b.x).mod(P256_P)
    val y3 = lambda.multiply(a.x.subtract(x3)).subtract(a.y).mod(P256_P)
    return P256Point(x3, y3)
}

private fun p256Negate(a: P256Point): P256Point = P256Point(a.x, P256_P.subtract(a.y).mod(P256_P))

private fun p256ScalarMult(k: BigInteger, p: P256Point?): P256Point? {
    if (p == null) return null
    var kk = k.mod(P256_N)
    if (kk.signum() == 0) return null
    var result: P256Point? = null
    var addend: P256Point? = p
    while (kk.signum() > 0) {
        if (kk.testBit(0)) result = p256Add(result, addend)
        addend = if (addend == null) null else p256Double(addend)
        kk = kk.shiftRight(1)
    }
    return result
}

private val P256_GENERATOR = P256Point(P256_GX, P256_GY)

private fun p256ScalarBaseMult(k: BigInteger): P256Point? = p256ScalarMult(k, P256_GENERATOR)

private fun fillFixed(value: BigInteger, length: Int, out: ByteArray, offset: Int) {
    val raw = value.toByteArray()
    var src = 0
    if (raw.size > 1 && raw[0] == 0.toByte()) src = 1
    val n = raw.size - src
    require(n <= length) { "playready: integer does not fit in $length bytes" }
    if (n > 0) raw.copyInto(out, offset + length - n, src, raw.size)
}

private fun encodeP256Point(pub: P256PublicKey): ByteArray {
    val out = ByteArray(P256_POINT_SIZE)
    fillFixed(pub.x, P256_COORD_SIZE, out, 0)
    fillFixed(pub.y, P256_COORD_SIZE, out, P256_COORD_SIZE)
    return out
}

internal fun decodeP256Point(raw: ByteArray): P256PublicKey {
    if (raw.size != P256_POINT_SIZE) {
        throw IllegalArgumentException("playready: expected 64-byte P-256 public key, got ${raw.size}")
    }
    val x = BigInteger(1, raw.copyOfRange(0, P256_COORD_SIZE))
    val y = BigInteger(1, raw.copyOfRange(P256_COORD_SIZE, P256_POINT_SIZE))
    if (!isP256Point(x, y)) throw IllegalArgumentException("playready: P-256 point is not on curve")
    return P256PublicKey(x, y)
}

internal fun encodeP256PointForTest(pub: P256PublicKey): ByteArray = encodeP256Point(pub)

private fun randomP256Scalar(): BigInteger {
    while (true) {
        val cand = BigInteger(1, AmCrypto.secureRandomBytes(32))
        if (cand.signum() > 0 && cand < P256_N) return cand
    }
}

internal fun generateP256Key(): P256PrivateKey {
    val d = randomP256Scalar()
    val point = p256ScalarBaseMult(d) ?: error("playready: degenerate P-256 base multiplication")
    return P256PrivateKey(d, P256PublicKey(point.x, point.y))
}

/**
 * Parses a 96-byte PlayReady .prd ECC-P256 key slot: 32-byte big-endian private
 * scalar followed by either 64 zero bytes or the `X || Y` public point, which
 * must equal d*G when non-zero.
 */
internal fun parseEccScalar96(raw: ByteArray): P256PrivateKey {
    if (raw.size != PRD_SCALAR_SIZE) {
        throw IllegalArgumentException("playready: expected 96-byte ECC key slot, got ${raw.size}")
    }
    val d = BigInteger(1, raw.copyOfRange(0, P256_COORD_SIZE))
    if (d.signum() <= 0 || d >= P256_N) throw IllegalArgumentException("playready: ECC-P256 private scalar out of range")
    val point = p256ScalarBaseMult(d) ?: error("playready: degenerate P-256 base multiplication")
    val pub = P256PublicKey(point.x, point.y)
    val tail = raw.copyOfRange(P256_COORD_SIZE, PRD_SCALAR_SIZE)
    if (tail.any { it.toInt() != 0 }) {
        val want = encodeP256Point(pub)
        if (!tail.contentEquals(want)) {
            throw IllegalArgumentException("playready: ECC-P256 public point in key slot does not match private scalar")
        }
    }
    return P256PrivateKey(d, pub)
}

internal fun encodeEccSlot96(priv: P256PrivateKey, includePub: Boolean = false): ByteArray {
    val slot = ByteArray(PRD_SCALAR_SIZE)
    fillFixed(priv.d, P256_COORD_SIZE, slot, 0)
    if (includePub) {
        val pub = encodeP256Point(priv.public)
        pub.copyInto(slot, P256_COORD_SIZE)
    }
    return slot
}

private fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

/** ECDSA-P256-SHA256 producing the 64-byte raw `r || s` signature used by PlayReady. */
internal fun signEcdsaRaw(priv: P256PrivateKey, msg: ByteArray): ByteArray {
    val z = BigInteger(1, sha256(msg))
    while (true) {
        val k = randomP256Scalar()
        val point = p256ScalarBaseMult(k) ?: continue
        val r = point.x.mod(P256_N)
        if (r.signum() == 0) continue
        val s = k.modInverse(P256_N).multiply(z.add(r.multiply(priv.d))).mod(P256_N)
        if (s.signum() == 0) continue
        val sig = ByteArray(64)
        fillFixed(r, 32, sig, 0)
        fillFixed(s, 32, sig, 32)
        return sig
    }
}

/** Verifies a 64-byte raw `r || s` ECDSA-P256-SHA256 signature. */
internal fun verifyEcdsaRaw(pub: P256PublicKey?, msg: ByteArray, sig: ByteArray): Boolean {
    if (sig.size != 64 || pub == null) return false
    val r = BigInteger(1, sig.copyOfRange(0, 32))
    val s = BigInteger(1, sig.copyOfRange(32, 64))
    if (r.signum() <= 0 || r >= P256_N || s.signum() <= 0 || s >= P256_N) return false
    val z = BigInteger(1, sha256(msg))
    val w = s.modInverse(P256_N)
    val u1 = z.multiply(w).mod(P256_N)
    val u2 = r.multiply(w).mod(P256_N)
    val p1 = p256ScalarBaseMult(u1)
    val p2 = p256ScalarMult(u2, p256Point(pub))
    val point = p256Add(p1, p2) ?: return false
    return point.x.mod(P256_N) == r
}

/** P-256 has p ≡ 3 (mod 4), so sqrt(a) = a^((p+1)/4) when a is a quadratic residue. */
private fun p256ModSqrt(a: BigInteger): BigInteger? {
    val root = a.mod(P256_P).modPow(P256_SQRT_EXP, P256_P)
    return if (root.multiply(root).mod(P256_P) == a.mod(P256_P)) root else null
}

/**
 * Decrypts a 128-byte ElGamal ciphertext `P1.x || P1.y || P2.x || P2.y` and
 * returns the 32-byte big-endian X coordinate of `M = P2 - d*P1`.
 */
internal fun elgamalDecrypt(priv: P256PrivateKey, ciphertext: ByteArray): ByteArray {
    if (ciphertext.size != 128) {
        throw IllegalArgumentException("playready: expected 128-byte ElGamal ciphertext, got ${ciphertext.size}")
    }
    val p1 = try {
        decodeP256Point(ciphertext.copyOfRange(0, 64))
    } catch (e: IllegalArgumentException) {
        throw IllegalArgumentException("playready: invalid ElGamal P1: ${e.message}")
    }
    val p2 = try {
        decodeP256Point(ciphertext.copyOfRange(64, 128))
    } catch (e: IllegalArgumentException) {
        throw IllegalArgumentException("playready: invalid ElGamal P2: ${e.message}")
    }
    val shared = p256ScalarMult(priv.d, p256Point(p1))
        ?: throw IllegalArgumentException("playready: degenerate ElGamal shared point")
    val m = p256Add(p256Point(p2), p256Negate(shared))
        ?: throw IllegalArgumentException("playready: ElGamal decryption produced invalid point")
    if (!isP256Point(m.x, m.y)) throw IllegalArgumentException("playready: ElGamal decryption produced invalid point")
    val out = ByteArray(32)
    fillFixed(m.x, 32, out, 0)
    return out
}

/** Encrypts a P-256 message point: `P1 = k*G`, `P2 = M + k*R` (128-byte encoding). */
internal fun elgamalEncryptPoint(recipientPub: P256PublicKey, messagePoint: P256PublicKey): ByteArray {
    val ephem = generateP256Key()
    val p1 = p256Point(ephem.public)
    val shared = p256ScalarMult(ephem.d, p256Point(recipientPub))
        ?: throw IllegalArgumentException("playready: degenerate ElGamal ciphertext")
    val p2 = p256Add(p256Point(messagePoint), shared)
        ?: throw IllegalArgumentException("playready: degenerate ElGamal ciphertext")
    val out = ByteArray(128)
    fillFixed(p1.x, 32, out, 0)
    fillFixed(p1.y, 32, out, 32)
    fillFixed(p2.x, 32, out, 64)
    fillFixed(p2.y, 32, out, 96)
    return out
}

/**
 * Encrypts a 16-byte content key (prefixed by a 16-byte integrity key, random
 * when not supplied) as a P-256 point. Mutates the first integrity-key byte as
 * needed until the 32-byte plaintext maps onto a valid curve point, returning
 * the ciphertext and the actual integrity key encoded in the point.
 */
internal fun elgamalEncryptWithIntegrity(
    pub: P256PublicKey,
    integrityKey: ByteArray?,
    contentKey: ByteArray,
): Pair<ByteArray, ByteArray> {
    if (contentKey.size != 16) {
        throw IllegalArgumentException("playready: content key must be 16 bytes, got ${contentKey.size}")
    }
    val plain = ByteArray(32)
    if (integrityKey != null && integrityKey.size == 16) {
        integrityKey.copyInto(plain, 0)
    } else {
        AmCrypto.secureRandomBytes(16).copyInto(plain, 0)
    }
    contentKey.copyInto(plain, 16)

    var mx: BigInteger? = null
    var my: BigInteger? = null
    for (attempt in 0 until 256) {
        val cand = BigInteger(1, plain)
        if (cand < P256_P) {
            val rhs = cand.multiply(cand).multiply(cand).subtract(P256_THREE.multiply(cand)).add(P256_B).mod(P256_P)
            val root = p256ModSqrt(rhs)
            if (root != null && isP256Point(cand, root)) {
                mx = cand
                my = root
                break
            }
        }
        plain[0] = ((plain[0].toInt() + 1) and 0xFF).toByte()
    }
    if (mx == null || my == null) throw IllegalArgumentException("playready: failed to map key payload onto P-256")

    val ephem = generateP256Key()
    val p1 = p256Point(ephem.public)
    val shared = p256ScalarMult(ephem.d, p256Point(pub))
        ?: throw IllegalArgumentException("playready: degenerate ElGamal ciphertext")
    val p2 = p256Add(P256Point(mx, my), shared)
        ?: throw IllegalArgumentException("playready: degenerate ElGamal ciphertext")
    val out = ByteArray(128)
    fillFixed(p1.x, 32, out, 0)
    fillFixed(p1.y, 32, out, 32)
    fillFixed(p2.x, 32, out, 64)
    fillFixed(p2.y, 32, out, 96)
    return Pair(out, plain.copyOfRange(0, 16))
}

internal fun elgamalEncrypt(pub: P256PublicKey, integrityKey: ByteArray?, contentKey: ByteArray): ByteArray =
    elgamalEncryptWithIntegrity(pub, integrityKey, contentKey).first
