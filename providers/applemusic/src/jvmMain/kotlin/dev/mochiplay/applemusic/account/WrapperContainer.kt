package dev.mochiplay.applemusic.account

import java.security.GeneralSecurityException
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

// Faithful Kotlin/JVM port of account/wrapper_container.go. The legacy wrapper
// packet is authenticated with a generated MD5/SHA-1 schedule before its TLV
// records are accepted; parse it only through wrapperRunFlow/Reader.decode.

class WrapperDecodeException(message: String) : Exception(message)

data class WrapperFields(
    val f1: Long,
    val f2: ByteArray,
    val f3: ByteArray,
    val f4: ByteArray,
    val f5: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is WrapperFields) return false
        return f1 == other.f1 && f2.contentEquals(other.f2) && f3.contentEquals(other.f3) &&
            f4.contentEquals(other.f4) && f5.contentEquals(other.f5)
    }

    override fun hashCode(): Int {
        var result = f1.hashCode()
        result = 31 * result + f2.contentHashCode()
        result = 31 * result + f3.contentHashCode()
        result = 31 * result + f4.contentHashCode()
        result = 31 * result + f5.contentHashCode()
        return result
    }
}

/** Public entry point for external wrapper packet decryption and field extraction. */
object WrapperContainerReader {
    fun decode(sampleBytes: ByteArray, aid: String): WrapperFields = wrapperRunFlow(sampleBytes, aid)
}

internal fun wrapperHexIntArray(hex: String): IntArray {
    if (hex.length and 1 != 0) throw IllegalArgumentException("odd hex table")
    return IntArray(hex.length / 2) { i ->
        val hi = hex[i * 2]
        val lo = hex[i * 2 + 1]
        fun nibble(c: Char): Int = when (c) {
            in '0'..'9' -> c - '0'
            in 'a'..'f' -> c - 'a' + 10
            in 'A'..'F' -> c - 'A' + 10
            else -> throw IllegalArgumentException("invalid hex table")
        }
        (nibble(hi) shl 4) or nibble(lo)
    }
}

internal fun wrapperToInts(data: ByteArray): IntArray = IntArray(data.size) { data[it].toInt() and 0xFF }
internal fun wrapperToBytes(data: IntArray): ByteArray = ByteArray(data.size) { data[it].toByte() }

// tables generated from wrapper_container.go
// Generated from wrapper_container.go; packed as hex to keep JVM <clinit> small.
internal val wrapperTPre = wrapperHexIntArray(
    "f234bb156112aeade7c887e223869932f42da8142307ffebf498c3a12b948d32e43cfd513551edf3f18ad1f13b84db00" +
    "f43dad443206fdeba59ac3a028948b3fe43ef9516556edfdf48a86a43b84db2af13cbb143a12affbe798d4e279d79939" +
    "f02dad482304f8c1f79ad5f72a81892aa03cbb453012f4f9e79edbe27fd19968a02da9132302aceba593c3a67d94dc33" +
    "e43caa513500edf3f48ad4a63b818100f43dad443204fdeba4c9c3f37f94dc6be46baf516001edf2a28a82f03bd1802a" +
    "f739bb106212fdafe7ccd4e229d79938a12daa482356acc1f79ad5f72a83892aa53cbb413112a9f2e7ccd1e27e85996f" +
    "f12df8492303fdebf49bc3f52d94dc"
)
internal val wrapperTablesInit = wrapperHexIntArray(
    "0ad686be53733c3588291192af9ad8e7633e0edee1b80714d5f80d676c36f46bad8c505b10de6f4ec20a2ddac6f2bb0c" +
    "09fa6dc9257042c9dda15fc96f07bf1b3022743028733024293025253022213026283023203076233021283027273025" +
    "203020723071291a202026247174203024203073243075713076753027223029"
)
internal val wrapperMask26 = wrapperHexIntArray("bfbfbfb7b7b7b7bfbfbfbff7f7f7f7fffffffff7f7f7f7ffffff")
internal val wrapperA2 = wrapperHexIntArray("48bcfa29e1c5cd599a8ee714527e9d52")
internal val wrapperB2 = wrapperHexIntArray("08f042e884970dc8460eddb7880a12837c")
internal val wrapperC2 = wrapperHexIntArray("7ca22b2f316f2ee3db2099258fc5c99b")
internal val wrapperMCA80 = wrapperHexIntArray("c40d9b710332cdcbc7aae3c21bb4b90a")
internal val wrapperM5FCF0 = wrapperHexIntArray("622033652038640a3030363463663020")
internal val wrapperM5FFD8 = wrapperHexIntArray("2063642033662062312035322031380a")
internal val wrapperP1 = wrapperHexIntArray("662062652036380a3030363436663020")
internal val wrapperP2 = wrapperHexIntArray("32662061382064312039362034612036")
internal val wrapperM1Out = wrapperHexIntArray("b23b2c23f9306504e7ac16d0d1ccd9e0")
internal val wrapperMutateZT = wrapperHexIntArray(
    "1c455d18495d1e495d191b5d45445d194a5d484e5d4e44774d4d4b491e484d5d1f4b5d4e1c5d191e5d184c5d444f5d1f" +
    "4c5d184b5d4d4a5d4a1f5d4c4c5d494b"
)
internal val wrapperS1InXor = wrapperHexIntArray("230c5cca24f4b4c3ff745a32430f4273")
internal val wrapperR0Zero = wrapperHexIntArray("8db1bfda706ca80b1a8a829abdfdd660")
internal val wrapperKFinalXor = wrapperHexIntArray("68799d3eb4732f993c9089f7d6a1458c")
internal val wrapperFXform: Array<IntArray> = arrayOf(
    wrapperHexIntArray("009c09c0b4165071c93fe6636c52a5e5bd3841336df6707c3751c79044ad8998663bff2fedb2c1fc272bd2da8b1c19a31ea61a11e1a1254668f9059ac8df0a327da76e8c3507ef671401cdb9af7a215ee0157794cae9f276c3a949ce59d89f87f0f826175f404f2d4b3efe4cbfb399699dc27b7404d00656852375a8fd8fabaeb0c4643cf736d91bbe9291f582f4c51fde4a47bcba0b8e8a4dc6ebe24ee812399b78b51810dd72ecd6e429f10d08cb7eb6d10ccf02fa2a575a8620558465ea619360d4d7ccacdb5dfb8853a4b76f8d3430796bd5e328ee5c9eb86a3aa245bb835442f3e7a07f1d0e2cd3dc9580aa03b173245b224397318158622e3d0f139648"),
    wrapperHexIntArray("00d0a6bad1ac5e12b09af29b39dd107632503fa74d19ee0ef6935b754252d5ec6c7e7dcac156032053be3060d7a1dcf9ef7bc0df47351fd91d6b11683bb7b30f80f8c7857f6ebf778dd3f7e29840b1c890da295408af4ed4a3910cf4fa34e4f517a8e133835c626f889e865feab4fceb8aa2b83821e59fed4a1bd66a78b23cde02bb8ee809a42f445579d22251186936fd31e748067aae64c29c15abf1ad8b61a0e9574994c6fbcb4b412ce31e672659b56de6c3bd0a04e074f0707324279d285acda91a97bc2efe724c65db82925d3e468f2a2b4f873dcc8c96992da543c9142545c57184f3aa8923663a01377c588113b905ce630d0bffb6951cd8c40716cf"),
    wrapperHexIntArray("00d7e3b8c21e30e4bc25e6e519058552401d3d72e8716f6593f70af8b692c724fa9a491aa75a6739bb96c4f2579f0ef32bd64c0b1554079baffb55bd23beb0ea6199b2168e70aea983cf5b12e75e4f11ecc0c5781f7b8a2984b302bfc6627f48fe8f0d77a12d34cb4a0f7d3ef6f42ffc4e948cb469829d536ed01881d82e98c33297ada291efdc885979aa37035f90149e7e31229c4bd11cff2ca4de6ae009f97a6cf5176350088dedd9c8956001dbac4289ccbaa564ce43b50636ebfd4104cd6d3a518044281bddd4f0586687d546745c107c8babe2a675a8563fdf13730cb168473b6bc938762145a0d386f1a3da4d5dd2c1b927e1e92a3c20b7333526caee"),
    wrapperHexIntArray("00f1ada41f5c82f9990d4094674d23b9a08889df3e77eda832bc41ff6af8ec0260db573c8f13d3fc9d1903b21238d7cf2f6646512a5684ae290f098bb678c8105b39a555d4dd7f6527d50c1506717d2220b747ba364fe8bff31c05e630818770ef75afceaaab634bdc86145e689f1a6195338dd6c476a7fa1d72ac6d91047ec7c579c91625f0d9b580cb85425f7a4ee597d058599b9ca983e27c8c50a631433f2890442dbb8a62f73798e0214abe115253b05ab46e480accee927bcd2cc0ca3b690ea3da6b26b3e32be774d8ea45b82464ebc6935d8e1e011773f5e13dfd359e4c181be9d1086cb1f2c33a2e0b49965434a1ded2f46ff6fefba2e4bd9a07c2c1"),
)
internal val wrapperS1RKs: Array<IntArray> = arrayOf(
    wrapperHexIntArray("df7c6a6151b82b209176b0400c881f37"),
    wrapperHexIntArray("db7269ffd7fa76c81bbcf29f4a04d9bf"),
    wrapperHexIntArray("36841e917c80c72ea7f2aed17008d819"),
    wrapperHexIntArray("dd97ab3fad9f732606e5c2c07a6505ee"),
    wrapperHexIntArray("dd6a2555a70f20bb7a988b84d707f8a2"),
    wrapperHexIntArray("c5bc946412bb6cc6182b3f5bbf241fe0"),
    wrapperHexIntArray("f27bcb924d5fd47288e340169a582cd0"),
    wrapperHexIntArray("5db6af4ec7ee839e980a3b2ad555ef58"),
    wrapperHexIntArray("b0e62bec65b3c4b438056bfaffebe864"),
)
internal val wrapperS2RKs: Array<IntArray> = arrayOf(
    wrapperHexIntArray("fd1b96454b0c9f15ec05a676823c7ea4"),
    wrapperHexIntArray("b91603723ec7923e21fb1f3ce3962abd"),
    wrapperHexIntArray("8f9c24bd49cdb256221910477fd6a2b4"),
    wrapperHexIntArray("635a7ee1b36ea8de3d4c7d47b8d3c78c"),
    wrapperHexIntArray("807f1359d2909012e2269c5ae0a57176"),
    wrapperHexIntArray("ad168be9f767467068f041079ce569be"),
    wrapperHexIntArray("1fea8e657a7b757bd938aa2b5ba260ef"),
    wrapperHexIntArray("198210b203cd526e4a1edf9b57f27b52"),
    wrapperHexIntArray("b525a259362501dcf9833df3b3428103"),
)

private data class WrapperLink(val used: IntArray, val c: Int)

private val wrapperS1InMap = intArrayOf(10, 11, 8, 9, 14, 15, 12, 13, 2, 3, 0, 1, 6, 7, 4, 5)

private val wrapperS12Links = arrayOf(
    WrapperLink(intArrayOf(8), 0xc4),
    WrapperLink(intArrayOf(9), 0x43),
    WrapperLink(intArrayOf(10), 0x36),
    WrapperLink(intArrayOf(11), 0x83),
    WrapperLink(intArrayOf(0, 8, 12), 0x5a),
    WrapperLink(intArrayOf(1, 9, 13), 0x28),
    WrapperLink(intArrayOf(2, 10, 14), 0xd5),
    WrapperLink(intArrayOf(3, 11, 15), 0x9a),
    WrapperLink(intArrayOf(0, 4, 12), 0x20),
    WrapperLink(intArrayOf(1, 5, 13), 0xc7),
    WrapperLink(intArrayOf(2, 6, 14), 0x2c),
    WrapperLink(intArrayOf(3, 7, 15), 0x68),
    WrapperLink(intArrayOf(4, 8, 12), 0x69),
    WrapperLink(intArrayOf(5, 9, 13), 0xb8),
    WrapperLink(intArrayOf(6, 10, 14), 0xd7),
    WrapperLink(intArrayOf(7, 11, 15), 0xcf),
)

private val wrapperOutLinks = arrayOf(
    WrapperLink(intArrayOf(1, 5, 9), 0x57),
    WrapperLink(intArrayOf(0, 4, 8), 0xe7),
    WrapperLink(intArrayOf(0, 8, 12), 0x2a),
    WrapperLink(intArrayOf(2, 6, 10), 0x95),
    WrapperLink(intArrayOf(6, 10, 14), 0xfc),
    WrapperLink(intArrayOf(3, 11, 15), 0x20),
    WrapperLink(intArrayOf(3, 7, 11), 0x4b),
    WrapperLink(intArrayOf(4), 0x70),
    WrapperLink(intArrayOf(2, 10, 14), 0xeb),
    WrapperLink(intArrayOf(4, 8, 12), 0xd7),
    WrapperLink(intArrayOf(5, 9, 13), 0x1b),
    WrapperLink(intArrayOf(7), 0x0b),
    WrapperLink(intArrayOf(7, 11, 15), 0xf1),
    WrapperLink(intArrayOf(5), 0x6c),
    WrapperLink(intArrayOf(6), 0xa8),
    WrapperLink(intArrayOf(1, 9, 13), 0xc6),
)

private val wrapperPosToFRow = intArrayOf(1, 0, 0, 2, 2, 3, 3, 0, 2, 0, 1, 3, 3, 1, 2, 1)

private val wrapperR0Deps: Array<IntArray> = arrayOf(
    intArrayOf(2, 7, 9),
    intArrayOf(10, 13, 15),
    intArrayOf(4, 8, 14),
    intArrayOf(5, 11, 12),
    intArrayOf(7),
    intArrayOf(13),
    intArrayOf(14),
    intArrayOf(11),
    intArrayOf(1, 2, 9),
    intArrayOf(0, 10, 15),
    intArrayOf(3, 4, 8),
    intArrayOf(5, 6, 12),
    intArrayOf(1, 2, 7),
    intArrayOf(0, 13, 15),
    intArrayOf(3, 8, 14),
    intArrayOf(5, 6, 11),
)

private fun aesMultiply(left: Int, right: Int): Int {
    var a = left and 0xFF
    var b = right and 0xFF
    var result = 0
    while (b != 0) {
        if (b and 1 != 0) result = result xor a
        val hi = a and 0x80
        a = (a shl 1) and 0xFF
        if (hi != 0) a = a xor 0x1B
        b = b ushr 1
    }
    return result and 0xFF
}

private fun invertAESFieldByte(v: Int): Int {
    val value = v and 0xFF
    if (value == 0) return 0
    var inv = 1
    var pow = value
    var exp = 254
    while (exp > 0) {
        if (exp and 1 != 0) inv = aesMultiply(inv, pow)
        pow = aesMultiply(pow, pow)
        exp = exp ushr 1
    }
    return inv
}

private fun aesSubstitute(v: Int): Int {
    val inv = invertAESFieldByte(v)
    var res = inv xor 0x63
    for (rot in 1..4) {
        res = res xor (((inv shl rot) or (inv ushr (8 - rot))) and 0xFF)
    }
    return res and 0xFF
}

private val aesSBox = IntArray(256) { aesSubstitute(it) }
private val aesInvSBox = IntArray(256).also { inv -> for (i in 0..255) inv[aesSBox[i]] = i }
private val wrapperFInv = Array(4) { row ->
    IntArray(256).also { inv -> for (i in 0..255) inv[wrapperFXform[row][i]] = i }
}
private val wrapperGM2 = IntArray(256) { aesMultiply(it, 2) }
private val wrapperGM3 = IntArray(256) { aesMultiply(it, 3) }
private val wrapperGM9 = IntArray(256) { aesMultiply(it, 9) }
private val wrapperGMB = IntArray(256) { aesMultiply(it, 11) }
private val wrapperGMD = IntArray(256) { aesMultiply(it, 13) }
private val wrapperGME = IntArray(256) { aesMultiply(it, 14) }

private fun wrapperShiftRows(s: IntArray): IntArray = intArrayOf(
    s[0], s[5], s[10], s[15],
    s[4], s[9], s[14], s[3],
    s[8], s[13], s[2], s[7],
    s[12], s[1], s[6], s[11],
)

private fun wrapperInvShiftRows(s: IntArray): IntArray = intArrayOf(
    s[0], s[13], s[10], s[7],
    s[4], s[1], s[14], s[11],
    s[8], s[5], s[2], s[15],
    s[12], s[9], s[6], s[3],
)

private fun wrapperMixCols(s: IntArray): IntArray {
    val out = IntArray(16)
    for (c in 0 until 4) {
        val a0 = s[4 * c]
        val a1 = s[4 * c + 1]
        val a2 = s[4 * c + 2]
        val a3 = s[4 * c + 3]
        out[4 * c] = wrapperGM2[a0] xor wrapperGM3[a1] xor a2 xor a3
        out[4 * c + 1] = a0 xor wrapperGM2[a1] xor wrapperGM3[a2] xor a3
        out[4 * c + 2] = a0 xor a1 xor wrapperGM2[a2] xor wrapperGM3[a3]
        out[4 * c + 3] = wrapperGM3[a0] xor a1 xor a2 xor wrapperGM2[a3]
    }
    return out
}

private fun wrapperInvMixCols(s: IntArray): IntArray {
    val out = IntArray(16)
    for (c in 0 until 4) {
        val a0 = s[4 * c]
        val a1 = s[4 * c + 1]
        val a2 = s[4 * c + 2]
        val a3 = s[4 * c + 3]
        out[4 * c] = wrapperGME[a0] xor wrapperGMB[a1] xor wrapperGMD[a2] xor wrapperGM9[a3]
        out[4 * c + 1] = wrapperGM9[a0] xor wrapperGME[a1] xor wrapperGMB[a2] xor wrapperGMD[a3]
        out[4 * c + 2] = wrapperGMD[a0] xor wrapperGM9[a1] xor wrapperGME[a2] xor wrapperGMB[a3]
        out[4 * c + 3] = wrapperGMB[a0] xor wrapperGMD[a1] xor wrapperGM9[a2] xor wrapperGME[a3]
    }
    return out
}

private val wrapperEqRKs = Array(9) { r -> wrapperInvMixCols(wrapperS2RKs[8 - r]) }

internal fun wrapperDeriveCA60(cb80_2: ByteArray): ByteArray {
    if (cb80_2.size != 16) throw WrapperDecodeException("cb80_2 must be 16 bytes")
    var s = IntArray(16) { i -> (cb80_2[wrapperS1InMap[i]].toInt() and 0xFF) xor wrapperS1InXor[i] }
    for (rk in wrapperS1RKs) {
        for (i in 0 until 16) s[i] = aesSBox[s[i]]
        s = wrapperMixCols(wrapperShiftRows(s))
        for (i in 0 until 16) s[i] = s[i] xor rk[i]
    }
    for (i in 0 until 16) s[i] = aesSBox[s[i]]
    s = wrapperShiftRows(s)

    var s2 = IntArray(16)
    for (i in 0 until 16) {
        var v = wrapperS12Links[i].c
        for (u in wrapperS12Links[i].used) v = v xor s[u]
        s2[i] = v
    }
    for (rk in wrapperS2RKs) {
        for (i in 0 until 16) s2[i] = aesSBox[s2[i]]
        s2 = wrapperMixCols(wrapperShiftRows(s2))
        for (i in 0 until 16) s2[i] = s2[i] xor rk[i]
    }
    for (i in 0 until 16) s2[i] = aesSBox[s2[i]]
    s2 = wrapperShiftRows(s2)

    val out = ByteArray(16)
    for (p in 0 until 16) {
        var v = wrapperOutLinks[p].c
        for (u in wrapperOutLinks[p].used) v = v xor s2[u]
        out[p] = wrapperFInv[wrapperPosToFRow[p]][v].toByte()
    }
    return out
}

internal fun wrapperDeriveAESKey(ca60: ByteArray): IntArray {
    if (ca60.size != 16) throw IllegalArgumentException("ca60 must be 16 bytes")
    var s = IntArray(16) { i ->
        var v = wrapperR0Zero[i]
        val ft = wrapperFXform[i and 3]
        for (p in wrapperR0Deps[i]) v = v xor ft[ca60[p].toInt() and 0xFF]
        v
    }
    for (rk in wrapperEqRKs) {
        for (i in 0 until 16) s[i] = aesInvSBox[s[i]]
        s = wrapperInvMixCols(wrapperInvShiftRows(s))
        for (i in 0 until 16) s[i] = s[i] xor rk[i]
    }
    for (i in 0 until 16) s[i] = aesInvSBox[s[i]]
    s = wrapperInvShiftRows(s)

    val u = Array(4) { IntArray(4) }
    val rows = intArrayOf(2, 3, 0, 1)
    for (c in 0 until 4) {
        for (j in 0 until 4) u[c][j] = s[4 * c + rows[j]]
    }
    val w = Array(4) { IntArray(4) }
    w[0] = u[0].copyOf()
    for (j in 0 until 4) {
        w[1][j] = u[1][j] xor u[2][j] xor u[3][j]
        w[2][j] = u[0][j] xor u[2][j] xor u[3][j]
        w[3][j] = u[0][j] xor u[1][j] xor u[2][j]
    }
    val key = IntArray(16)
    for (c in 0 until 4) {
        for (j in 0 until 4) key[4 * c + j] = w[c][j] xor wrapperKFinalXor[4 * c + j]
    }
    return key
}

private fun wrapperAesEncryptBlock(key: ByteArray, block: ByteArray): ByteArray {
    if (block.size != 16) throw WrapperDecodeException("AES block must be 16 bytes")
    return try {
        val cipher = Cipher.getInstance("AES/ECB/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
        cipher.doFinal(block)
    } catch (e: GeneralSecurityException) {
        throw WrapperDecodeException("AES block encryption failed: ${e.message}")
    } catch (e: IllegalArgumentException) {
        throw WrapperDecodeException("AES block encryption failed: ${e.message}")
    }
}

internal fun wrapperXformCT(ca60: ByteArray, iv: ByteArray, ct: ByteArray): ByteArray {
    if (ca60.size != 16 || iv.size != 16 || ct.isEmpty() || ct.size % 16 != 0) {
        throw WrapperDecodeException("invalid ca60/iv/ct length")
    }
    val key = wrapperToBytes(wrapperDeriveAESKey(ca60))
    val out = ByteArray(ct.size)
    try {
        val cipher = Cipher.getInstance("AES/ECB/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"))
        var prev = iv
        var off = 0
        while (off < ct.size) {
            val dec = cipher.doFinal(ct, off, 16)
            for (j in 0 until 16) {
                out[off + j] = (dec[j].toInt() xor prev[j].toInt() xor wrapperM1Out[j]).toByte()
            }
            prev = ct.copyOfRange(off, off + 16)
            off += 16
        }
    } catch (e: GeneralSecurityException) {
        throw WrapperDecodeException("AES block decryption failed: ${e.message}")
    }
    return out
}

internal fun wrapperInitState(
    prepared: IntArray,
    length: Int,
    a: IntArray,
    b: IntArray,
    c: IntArray,
    size: Int,
): IntArray {
    val out = IntArray(size)
    for (i in 0 until size) {
        val j = i % length
        val cc = j and 15
        val v = a[cc] xor (prepared[j] and 0xFF) xor ((cc * 81) and 0xFF) xor b[cc + 1] xor c[cc]
        out[i] = (2 * v + (v xor 0x7F) + 0xFE) and 0xFF
    }
    return out
}

internal fun wrapperDiffuseByte(a: Int, b: Int, c: Int, d: Int): Int {
    val a8 = (a + 0x83) and 0xFF
    val b8 = (b + 0x83) and 0xFF
    val c8 = (c + 0x83) and 0xFF
    val d8 = (d + 0x83) and 0xFF
    return ((a8 xor wrapperRotl8(b8, 3)) + wrapperRotl8(c8, 5) - wrapperRotl8(d8, 7) + 0x7D) and 0xFF
}

internal fun wrapperDiffuseState(state: IntArray, steps: Int): IntArray {
    val st = state.copyOf()
    for (step in 0 until steps) {
        val slot = step % 319
        val i1 = ((step - 13).toUInt() % 319u).toInt()
        val i2 = ((step - 57).toUInt() % 319u).toInt()
        val i3 = ((step - 155).toUInt() % 319u).toInt()
        st[slot] = wrapperDiffuseByte(st[slot], st[i1], st[i2], st[i3])
    }
    return st
}

internal fun wrapperFoldTables(buf16: IntArray, tables: IntArray): IntArray {
    val out = buf16.copyOf()
    val n = out.size
    for (i in tables.indices) out[i % n] = out[i % n] xor (tables[i] and 0xFF)
    return out
}

internal fun wrapperFoldStatePlus83(buf16: IntArray, state: IntArray): IntArray {
    val out = buf16.copyOf()
    val n = out.size
    for (i in state.indices) out[i % n] = out[i % n] xor ((state[i] + 0x83) and 0xFF)
    return out
}

internal fun wrapperMutateB(state: IntArray, tables: IntArray): IntArray {
    if (state.size != 319 || tables.size != 128) throw WrapperDecodeException("invalid state/tables length")
    val b = IntArray(448)
    state.copyInto(b, 0, 0, 319)
    tables.copyInto(b, 320, 0, 128)
    val b0 = b.copyOf()
    val c = IntArray(16)
// extracted lines 551..761
    var v0: Long = (b[((320L + ((((b0[(40L).toInt()].toLong()) + 131L) and 255L) and 63L))).toInt()].toLong())
    var v1: Long = (b[((384L + ((((b0[(52L).toInt()].toLong()) + 131L) and 255L) and 63L))).toInt()].toLong())
    var t0: Long = (((16L xor (v1 and 16L)) xor ((b0[(356L).toInt()].toLong()) and 16L)) xor (v1 and (b0[(356L).toInt()].toLong())))
    var t1: Long = (((123L xor ((b0[(356L).toInt()].toLong()) and 32L)) xor (t0 and 223L)) xor (((b0[(356L).toInt()].toLong()) and t0) and 32L))
    var t3: Long = (((v0 and 117L) xor ((b0[(353L).toInt()].toLong()) and 138L)) xor 16L)
    var t4: Long = (((91L xor t1) xor (t3 and 164L)) xor (t1 and t3))
    var t6: Long = ((t4 and 43L) or ((t1 xor 91L) and t3))
    b[(94L).toInt()] = (mask8((((b0[(94L).toInt()].toLong()) - t6) and 255L))).toInt()
    var v3: Long = (wrapperMutateZT[(((((b0[(85L).toInt()].toLong()) + 131L) and 255L) and 63L)).toInt()].toLong())
    b[(64L).toInt()] = (mask8(((((((((b0[(64L).toInt()].toLong()) + 131L) and 255L) xor 10L) xor (v3 and 10L)) xor 34L) + 125L) and 255L))).toInt()
    var v5: Long = (b[((320L + ((((b0[(157L).toInt()].toLong()) + 131L) and 255L) and 63L))).toInt()].toLong())
    var v6: Long = (b[((320L + ((((b0[(104L).toInt()].toLong()) + 131L) and 255L) and 63L))).toInt()].toLong())
    var w7: Long = mask8(236L)
    b[(328L).toInt()] = (mask8(w7)).toInt()
    b[(175L).toInt()] = (mask8(((((b0[(175L).toInt()].toLong()) - (b0[(52L).toInt()].toLong())) + 125L) and 255L))).toInt()
    var v9: Long = (b[((384L + ((((b0[(44L).toInt()].toLong()) + 131L) and 255L) and 63L))).toInt()].toLong())
    b[(100L).toInt()] = (mask8((((b0[(100L).toInt()].toLong()) + 253L) and 255L))).toInt()
    var v11: Long = (b[((320L + ((((b0[(17L).toInt()].toLong()) + 131L) and 255L) and 63L))).toInt()].toLong())
    b[(387L).toInt()] = (mask8(((((v11 xor 16L) + ((b0[(387L).toInt()].toLong()) xor 16L)) and 255L) xor 16L))).toInt()
    var v13: Long = (wrapperMutateZT[(((((b0[(57L).toInt()].toLong()) + 131L) and 255L) and 63L)).toInt()].toLong())
    b[(101L).toInt()] = (mask8((((b0[(101L).toInt()].toLong()) - wrapperFloorDiv(((((b0[(416L).toInt()].toLong()) and 140L) xor (v13 and 115L)) xor 113L), 3L)) and 255L))).toInt()
    var v15: Long = (wrapperMutateZT[(((((b0[(217L).toInt()].toLong()) + 131L) and 255L) and 63L)).toInt()].toLong())
    var t21: Long = ((16L xor ((b0[(399L).toInt()].toLong()) and 127L)) xor (((b0[(399L).toInt()].toLong()) and v15) and 201L))
    var t22: Long = (((52L xor (v15 and 54L)) xor (t21 and 203L)) xor ((v15 and t21) and 54L))
    b[(249L).toInt()] = (mask8((((b0[(249L).toInt()].toLong()) - (shrGo((((b0[(7L).toInt()].toLong()) + 131L) and 255L), 1L) or t22)) and 255L))).toInt()
    b[(30L).toInt()] = (mask8(((((((b0[(30L).toInt()].toLong()) + 131L) and 255L) xor 88L) + 125L) and 255L))).toInt()
    var v18: Long = (b[((320L + ((((b0[(241L).toInt()].toLong()) + 131L) and 255L) and 63L))).toInt()].toLong())
    b[(215L).toInt()] = (mask8(((wrapperPow3((((v18 and 200L) xor ((b0[(384L).toInt()].toLong()) and 55L)) xor 16L)) + 125L) and 255L))).toInt()
    var t38: Long = (((128L xor ((((b0[(21L).toInt()].toLong()) + 131L) and 255L) and 127L)) xor ((((b0[(109L).toInt()].toLong()) + 131L) and 255L) and 127L)) xor ((((b0[(21L).toInt()].toLong()) + 131L) and 255L) and (((b0[(109L).toInt()].toLong()) + 131L) and 255L)))
    var t39: Long = (((((b0[(21L).toInt()].toLong()) + 131L) and 255L) and (((b0[(109L).toInt()].toLong()) + 131L) and 255L)) or (t38 and 115L))
    var v20: Long = (b[((320L + ((46L - (wrapperPow3(t39) + 238L)) and 63L))).toInt()].toLong())
    b[(447L).toInt()] = (mask8(v20)).toInt()
    var v22: Long = (b[((320L + ((((b0[(13L).toInt()].toLong()) + 131L) and 255L) and 63L))).toInt()].toLong())
    var t72: Long = (wrapperCond((((wrapperPow3(((b0[(146L).toInt()].toLong()) + 131L)) + 96L) and 7L) != 0L), wrapperRotl8I64((v22 and 44L), (wrapperPow3(((b0[(146L).toInt()].toLong()) + 131L)) + 96L)), 0L) xor 16L)
    var w23: Long = mask8(t72)
    b[(382L).toInt()] = (mask8(w23)).toInt()
    var v24: Long = (b[((384L + ((((b0[(220L).toInt()].toLong()) + 131L) and 255L) and 63L))).toInt()].toLong())
    var t83: Long = (((16L xor (b0[(394L).toInt()].toLong())) xor ((((b0[(131L).toInt()].toLong()) + 131L) and 255L) and 239L)) xor ((b0[(394L).toInt()].toLong()) and (((b0[(131L).toInt()].toLong()) + 131L) and 255L)))
    var t88: Long = (((((b0[(131L).toInt()].toLong()) + 131L) and 16L) xor ((((b0[(131L).toInt()].toLong()) + 131L) and 255L) and (b0[(394L).toInt()].toLong()))) or ((t83 and 16L) xor (t83 and (b0[(401L).toInt()].toLong()))))
    var w25: Long = mask8((((((b0[(331L).toInt()].toLong()) xor 16L) + wrapperCond(((v24 and 7L) != 0L), wrapperRotl8I64(t88, (-(v24 and 7L))), 0L)) and 255L) xor 16L))
    b[(331L).toInt()] = (mask8(w25)).toInt()
    var v26: Long = (b[((384L + ((((b0[(27L).toInt()].toLong()) + 131L) and 255L) and 63L))).toInt()].toLong())
    var t131: Long = (wrapperCond((((wrapperPow2((v26 xor 16L)) + 96L) and 7L) != 0L), wrapperRotl8I64(shrGo((((b0[(10L).toInt()].toLong()) + 131L) and 255L), 1L), (-(wrapperPow2((v26 xor 16L)) + 96L))), 0L) xor 169L)
    var w27: Long = mask8((((b0[(67L).toInt()].toLong()) - (t131 xor 169L)) and 255L))
    b[(67L).toInt()] = (mask8(w27)).toInt()
    var v28: Long = (wrapperMutateZT[(((((b0[(136L).toInt()].toLong()) + 131L) and 255L) and 63L)).toInt()].toLong())
    b[(195L).toInt()] = (mask8((((((b0[(195L).toInt()].toLong()) + 62L) and 255L) - (v28 and 172L)) and 255L))).toInt()
    var v30: Long = (b[((320L + ((((b0[(182L).toInt()].toLong()) + 131L) and 255L) and 63L))).toInt()].toLong())
    var v31: Long = (b[((320L + ((((b0[(196L).toInt()].toLong()) + 131L) and 255L) and 63L))).toInt()].toLong())
    var v32: Long = (b[((384L + ((((b0[(127L).toInt()].toLong()) + 131L) and 255L) and 63L))).toInt()].toLong())
    var v33: Long = (b[((384L + ((((b0[(21L).toInt()].toLong()) + 131L) and 255L) and 63L))).toInt()].toLong())
    var v34: Long = (wrapperMutateZT[(((((b0[(56L).toInt()].toLong()) + 131L) and 255L) and 63L)).toInt()].toLong())
    var t135: Long = (((16L xor (v33 and 239L)) xor (v31 and 239L)) xor (v33 and v31))
    var t138: Long = (((v33 xor 16L) and (v31 xor 16L)) or ((((t135 - (shlGo(t135, 1L) and 52L)) + 26L) and 73L) xor 8L))
    var w35: Long = mask8((((((b0[(424L).toInt()].toLong()) xor 16L) + ((16L - t138) + ((v32 xor 16L) + 240L))) and 255L) xor 16L))
    b[(424L).toInt()] = (mask8(w35)).toInt()
    var v36: Long = (b[((384L + ((((b0[(65L).toInt()].toLong()) + 131L) and 255L) and 63L))).toInt()].toLong())
    b[(370L).toInt()] = (mask8(((16L xor ((((b0[(140L).toInt()].toLong()) + 131L) and 255L) and 36L)) xor (((((b0[(140L).toInt()].toLong()) + 131L) and 255L) and v36) and 2L)))).toInt()
    b[(151L).toInt()] = (mask8(125L)).toInt()
    var w39: Long = mask8(wrapperFloorDiv((((((b0[(134L).toInt()].toLong()) + 131L) and 255L) and 137L) or 36L), 5L))
    b[(322L).toInt()] = (mask8(w39)).toInt()
    var v40: Long = (b[((320L + ((((b0[(39L).toInt()].toLong()) + 131L) and 255L) and 63L))).toInt()].toLong())
    var t150: Long = (((((v40 xor 16L) + 18L) and 50L) xor 32L) or (wrapperFloorDiv(((b0[(340L).toInt()].toLong()) xor 16L), 3L) and 77L))
    b[(331L).toInt()] = (mask8(((((w25 xor 16L) + t150) and 255L) xor 16L))).toInt()
    var v42: Long = (wrapperMutateZT[(((((b0[(201L).toInt()].toLong()) + 131L) and 255L) and 63L)).toInt()].toLong())
    b[(237L).toInt()] = (mask8((((v42 xor 130L) + (b0[(237L).toInt()].toLong())) and 255L))).toInt()
    var v44: Long = (b[((384L + ((((b0[(120L).toInt()].toLong()) + 131L) and 255L) and 63L))).toInt()].toLong())
    var v45: Long = (b[((320L + ((((v30 xor 16L) + 13L) and 255L) and 63L))).toInt()].toLong())
    var t158: Long = ((shrGo(v45, 1L) xor 8L) and (w7 xor 16L))
    var t159: Long = (t158 or ((w7 xor 239L) and (((b0[(208L).toInt()].toLong()) + 174L) and 255L)))
    b[(336L).toInt()] = (mask8((((((b0[(336L).toInt()].toLong()) xor 16L) + t159) and 255L) xor 16L))).toInt()
    var v47: Long = (b[((384L + ((((b0[(162L).toInt()].toLong()) + 131L) and 255L) and 63L))).toInt()].toLong())
    var t175: Long = ((16L xor ((b0[(324L).toInt()].toLong()) and 126L)) xor (((b0[(324L).toInt()].toLong()) and v47) and 129L))
    b[(395L).toInt()] = (mask8((shrGo((((16L xor (t175 and 239L)) xor (v47 and 126L)) xor ((t175 and v47) and 126L)), 1L) xor (b0[(395L).toInt()].toLong())))).toInt()
    var v49: Long = (b[((320L + ((((b0[(65L).toInt()].toLong()) + 131L) and 255L) and 63L))).toInt()].toLong())
    b[(357L).toInt()] = (mask8((((((v49 xor 16L) + 49L) and 255L) xor 18L) xor (b0[(357L).toInt()].toLong())))).toInt()
    b[(437L).toInt()] = (mask8(((((((b0[(437L).toInt()].toLong()) xor 16L) + 125L) + (0L - (b0[(103L).toInt()].toLong()))) and 255L) xor 16L))).toInt()
    var v52: Long = (b[((384L + ((((b0[(173L).toInt()].toLong()) + 131L) and 255L) and 63L))).toInt()].toLong())
    b[(227L).toInt()] = (mask8((((((b0[(227L).toInt()].toLong()) + 224L) and 255L) + (((254L * (v52 xor 16L)) + 32L) and 255L)) and 255L))).toInt()
    var v54: Long = (b[((384L + (wrapperFloorDiv((v34 xor 155L), 3L) and 63L))).toInt()].toLong())
    b[(384L).toInt()] = (mask8((((b0[(384L).toInt()].toLong()) xor v54) xor 16L))).toInt()
    b[(351L).toInt()] = (mask8(((((((127L * wrapperPow2((b0[(26L).toInt()].toLong()))) + (122L * (b0[(26L).toInt()].toLong()))) + 7L) + (((b0[(351L).toInt()].toLong()) xor 16L) + 240L)) and 255L) xor 16L))).toInt()
    var v57: Long = (b[((320L + ((((b0[(136L).toInt()].toLong()) + 131L) and 255L) and 63L))).toInt()].toLong())
    var t208: Long = (((16L xor (v57 and 239L)) xor ((b0[(386L).toInt()].toLong()) and 239L)) xor (v57 and (b0[(386L).toInt()].toLong())))
    var t210: Long = ((((16L xor (v57 and 16L)) xor ((b0[(386L).toInt()].toLong()) and 16L)) xor (v57 and (b0[(386L).toInt()].toLong()))) or ((t208 and 16L) xor (t208 and (b0[(379L).toInt()].toLong()))))
    b[(359L).toInt()] = (mask8(((((shrGo((b0[(375L).toInt()].toLong()), 1L) xor 8L) and t210) or (((shrGo((b0[(375L).toInt()].toLong()), 1L) and 61L) xor 8L) or (t210 and 189L))) xor 16L))).toInt()
    var t233: Long = ((((((b0[(92L).toInt()].toLong()) + 131L) and 255L) and 239L) xor ((b0[(423L).toInt()].toLong()) and 138L)) xor ((((b0[(92L).toInt()].toLong()) + 131L) and 255L) and (b0[(423L).toInt()].toLong())))
    var t241: Long = (wrapperFloorDiv((((b0[(155L).toInt()].toLong()) + 131L) and 255L), 5L) and 7L)
    var t251: Long = (wrapperCond((t241 != 0L), wrapperRotl8I64(t233, t241), 0L) xor 123L)
    var t254: Long = ((((shlGo(t251, 1L) and 254L) xor 246L) + (t251 xor 132L)) and 255L)
    b[(396L).toInt()] = (mask8((((t254 - ((b0[(396L).toInt()].toLong()) xor 16L)) and 255L) xor 239L))).toInt()
    b[(346L).toInt()] = (mask8(((b0[(346L).toInt()].toLong()) xor 253L))).toInt()
    b[(344L).toInt()] = (mask8((((((((b0[(344L).toInt()].toLong()) xor 16L) + 191L) + ((83L * wrapperPow2(((b0[(367L).toInt()].toLong()) xor 16L))) + (128L * ((b0[(367L).toInt()].toLong()) xor 16L)))) + 65L) and 255L) xor 16L))).toInt()
    var v62: Long = (b[((320L + ((((b0[(116L).toInt()].toLong()) + 131L) and 255L) and 63L))).toInt()].toLong())
    var v63: Long = (b[((384L + ((((b0[(85L).toInt()].toLong()) + 131L) and 255L) and 63L))).toInt()].toLong())
    b[(96L).toInt()] = (mask8((((254L * (v63 xor 16L)) + 124L) and 255L))).toInt()
    var v65: Long = (b[((320L + (((((((b0[(39L).toInt()].toLong()) + 131L) and 102L) + (((shrGo((((b0[(39L).toInt()].toLong()) + 131L) and 255L), 1L) and 51L) xor 34L) xor 93L)) + 7L) and 63L) xor 32L))).toInt()].toLong())
    var v66: Long = (wrapperMutateZT[(((((b0[(33L).toInt()].toLong()) + 131L) and 255L) and 63L)).toInt()].toLong())
    b[(374L).toInt()] = (mask8(((((16L xor (v65 and 125L)) xor (v66 and 16L)) xor (v65 and v66)) xor (b0[(374L).toInt()].toLong())))).toInt()
    var v68: Long = (b[((384L + ((((b0[(105L).toInt()].toLong()) + 131L) and 255L) and 63L))).toInt()].toLong())
    var v69: Long = (b[((384L + ((((b0[(239L).toInt()].toLong()) + 131L) and 255L) and 63L))).toInt()].toLong())
    var v70: Long = (wrapperMutateZT[(((((b0[(239L).toInt()].toLong()) + 131L) and 255L) and 63L)).toInt()].toLong())
    var t294: Long = (((((b0[(355L).toInt()].toLong()) and 16L) xor ((b0[(340L).toInt()].toLong()) and 111L)) xor ((b0[(355L).toInt()].toLong()) and (b0[(340L).toInt()].toLong()))) or ((((b0[(221L).toInt()].toLong()) + 131L) and 255L) and ((b0[(355L).toInt()].toLong()) xor 16L)))
    b[(442L).toInt()] = (mask8(((((((b0[(142L).toInt()].toLong()) + 131L) and 255L) and 128L) xor 16L) xor (t294 and 127L)))).toInt()
    var v72: Long = (b[((320L + ((((b0[(171L).toInt()].toLong()) + 131L) and 255L) and 63L))).toInt()].toLong())
    b[(44L).toInt()] = (mask8(((((((((b0[(44L).toInt()].toLong()) + 131L) and 255L) xor 247L) xor (((((wrapperFloorDiv((v72 xor 16L), 5L) + 205L) + (b0[(24L).toInt()].toLong())) + 54L) and 255L) xor 54L)) xor 65L) + 125L) and 255L))).toInt()
    b[(424L).toInt()] = (mask8(((((((((b0[(330L).toInt()].toLong()) and 32L) or (shrGo((((b0[(137L).toInt()].toLong()) + 131L) and 255L), 1L) and 95L)) - (((b0[(137L).toInt()].toLong()) + 131L) and 182L)) + 91L) and 255L) xor w35) xor 91L))).toInt()
    b[(345L).toInt()] = (mask8((((3L * (((w27 + 131L) and 79L) xor 32L)) and 255L) xor (b0[(345L).toInt()].toLong())))).toInt()
    b[(371L).toInt()] = (mask8(165L)).toInt()
    b[(420L).toInt()] = (mask8(((b0[(420L).toInt()].toLong()) xor 189L))).toInt()
    var v78: Long = (b[((320L + ((((b0[(37L).toInt()].toLong()) + 131L) and 255L) and 63L))).toInt()].toLong())
    var t319: Long = (((((((b0[(401L).toInt()].toLong()) and 161L) xor (v78 and 94L)) xor 30L) + (b0[(188L).toInt()].toLong())) + 131L) and 255L)
    var w79: Long = mask8(((t319 + 125L) and 255L))
    b[(188L).toInt()] = (mask8(w79)).toInt()
    var v80: Long = (wrapperMutateZT[(((((b0[(193L).toInt()].toLong()) + 131L) and 255L) and 63L)).toInt()].toLong())
    var t323: Long = (((b0[(404L).toInt()].toLong()) xor 16L) and ((v80 xor 125L) or (((b0[(61L).toInt()].toLong()) + 131L) and 255L)))
    var t325: Long = (t323 or ((v80 xor 125L) and (((b0[(61L).toInt()].toLong()) + 131L) and 255L)))
    b[(358L).toInt()] = (mask8((((((b0[(358L).toInt()].toLong()) xor 16L) - t325) and 255L) xor 16L))).toInt()
    var v82: Long = (b[((320L + ((((b0[(159L).toInt()].toLong()) + 131L) and 255L) and 63L))).toInt()].toLong())
    var t329: Long = (((16L xor v69) xor ((((b0[(148L).toInt()].toLong()) + 131L) and 255L) and 239L)) xor (v69 and (((b0[(148L).toInt()].toLong()) + 131L) and 255L)))
    b[(372L).toInt()] = (mask8(((((((16L xor (v82 and 23L)) xor (t329 and 2L)) xor ((v82 and t329) and 6L)) and 223L) xor (b0[(372L).toInt()].toLong())) xor 32L))).toInt()
    var t345: Long = (((16L xor (b0[(417L).toInt()].toLong())) xor ((((b0[(116L).toInt()].toLong()) + 131L) and 255L) and 239L)) xor ((b0[(417L).toInt()].toLong()) and (((b0[(116L).toInt()].toLong()) + 131L) and 255L)))
    var t347: Long = (((t345 and 16L) xor (t345 and (b0[(350L).toInt()].toLong()))) or (((b0[(417L).toInt()].toLong()) xor 16L) and (((b0[(116L).toInt()].toLong()) + 131L) and 255L)))
    var t353: Long = shrGo(((((((b0[(39L).toInt()].toLong()) + 131L) and 102L) + ((shrGo((((b0[(39L).toInt()].toLong()) + 131L) and 255L), 1L) and 51L) xor 127L)) + 231L) and 255L), 1L)
    var t368: Long = ((t347 and (w39 xor 16L)) or ((w39 xor 16L) and t353))
    var t371: Long = ((t347 and t353) or t368)
    b[(348L).toInt()] = (mask8((t371 xor 16L))).toInt()
    var v85: Long = (b[((384L + (((w79 + 131L) and 255L) and 63L))).toInt()].toLong())
    var v86: Long = (b[((384L + ((((b0[(41L).toInt()].toLong()) + 131L) and 255L) and 63L))).toInt()].toLong())
    var t383: Long = (((16L xor v86) xor ((((b0[(247L).toInt()].toLong()) + 131L) and 255L) and 239L)) xor (v86 and (((b0[(247L).toInt()].toLong()) + 131L) and 255L)))
    var t394: Long = (((((b0[(247L).toInt()].toLong()) + 131L) and 16L) xor ((((b0[(247L).toInt()].toLong()) + 131L) and 255L) and v86)) or ((t383 and 16L) xor (t383 and (b0[(416L).toInt()].toLong()))))
    var t409: Long = wrapperCond(((((b0[(4L).toInt()].toLong()) + 131L) and 7L) != 0L), wrapperRotl8I64(((b0[(431L).toInt()].toLong()) xor 16L), ((b0[(4L).toInt()].toLong()) + 131L)), 0L)
    var t418: Long = (t394 and t409)
    var t425: Long = ((w23 xor 16L) and t409)
    var t431: Long = ((t394 and (w23 xor 16L)) or t425)
    var t439: Long = (((((b0[(355L).toInt()].toLong()) xor 16L) + 127L) + (t418 or t431)) and 255L)
    b[(355L).toInt()] = (mask8((((t439 + 1L) and 255L) xor 144L))).toInt()
    b[(340L).toInt()] = (mask8(((wrapperPow2(((((b0[(443L).toInt()].toLong()) and 51L) xor ((b0[(373L).toInt()].toLong()) and 239L)) xor ((b0[(443L).toInt()].toLong()) and (b0[(373L).toInt()].toLong())))) and 255L) xor 16L))).toInt()
    var t461: Long = (((((b0[(362L).toInt()].toLong()) xor 16L) + 118L) + ((((b0[(323L).toInt()].toLong()) xor 16L) + 246L) - ((b0[(445L).toInt()].toLong()) and 37L))) and 255L)
    b[(362L).toInt()] = (mask8((((t461 + 10L) and 255L) xor 144L))).toInt()
    c[(0L).toInt()] = (mask8(220L)).toInt()
    c[(1L).toInt()] = (mask8(21L)).toInt()
    c[(2L).toInt()] = (mask8(131L)).toInt()
    var w93: Long = mask8(105L)
    c[(3L).toInt()] = (mask8(w93)).toInt()
    c[(4L).toInt()] = (mask8(27L)).toInt()
    c[(5L).toInt()] = (mask8(42L)).toInt()
    var w96: Long = mask8(213L)
    c[(6L).toInt()] = (mask8(w96)).toInt()
    c[(7L).toInt()] = (mask8(211L)).toInt()
    var w98: Long = mask8(223L)
    c[(8L).toInt()] = (mask8(w98)).toInt()
    c[(9L).toInt()] = (mask8(178L)).toInt()
    var w100: Long = mask8(251L)
    c[(10L).toInt()] = (mask8(w100)).toInt()
    c[(11L).toInt()] = (mask8(218L)).toInt()
    var w102: Long = mask8(3L)
    c[(12L).toInt()] = (mask8(w102)).toInt()
    var w103: Long = mask8(172L)
    c[(13L).toInt()] = (mask8(w103)).toInt()
    c[(14L).toInt()] = (mask8(161L)).toInt()
    c[(15L).toInt()] = (mask8(18L)).toInt()
    var w106: Long = mask8(83L)
    c[(0L).toInt()] = (mask8(w106)).toInt()
    c[(1L).toInt()] = (mask8(9L)).toInt()
    var w108: Long = mask8(28L)
    c[(2L).toInt()] = (mask8(w108)).toInt()
    var w109: Long = mask8((((((((((b0[(39L).toInt()].toLong()) + 131L) and 102L) + (((shrGo((((b0[(39L).toInt()].toLong()) + 131L) and 255L), 1L) and 51L) xor 34L) xor 93L)) + 214L) + ((w93 xor 113L) + 143L)) + 2L) and 255L) xor 241L))
    c[(3L).toInt()] = (mask8(w109)).toInt()
    var w110: Long = mask8(22L)
    c[(4L).toInt()] = (mask8(w110)).toInt()
    c[(5L).toInt()] = (mask8(27L)).toInt()
    var w112: Long = mask8(((((wrapperFloorDiv((v9 xor 16L), 5L) xor 112L) + ((((w96 xor 230L) xor 205L) xor 200L) xor 46L)) and 255L) xor 205L))
    c[(6L).toInt()] = (mask8(w112)).toInt()
    var w113: Long = mask8(140L)
    c[(7L).toInt()] = (mask8(w113)).toInt()
    var t490: Long = ((((((((b0[(69L).toInt()].toLong()) + 131L) and 85L) xor 34L) * (v62 xor 239L)) + (w98 xor 199L)) + 97L) and 255L)
    var w114: Long = mask8((t490 xor 199L))
    c[(8L).toInt()] = (mask8(w114)).toInt()
    c[(9L).toInt()] = (mask8(8L)).toInt()
    var w116: Long = mask8(((((((w100 xor 99L) + 205L) + ((127L * wrapperPow3(t39)) + (128L * t39))) + 51L) and 255L) xor 99L))
    c[(10L).toInt()] = (mask8(w116)).toInt()
    c[(11L).toInt()] = (mask8(46L)).toInt()
    var t505: Long = (((b0[(393L).toInt()].toLong()) xor 16L) and ((v44 xor 16L) or ((b0[(401L).toInt()].toLong()) xor 16L)))
    var t506: Long = ((((16L xor (v44 and 16L)) xor ((b0[(401L).toInt()].toLong()) and 16L)) xor (v44 and (b0[(401L).toInt()].toLong()))) or t505)
    var w118: Long = mask8((((((233L - (((t506 and 95L) xor ((b0[(437L).toInt()].toLong()) and 79L)) xor (t506 and (b0[(437L).toInt()].toLong())))) + ((w102 xor 27L) + 229L)) + 18L) and 255L) xor 155L))
    c[(12L).toInt()] = (mask8(w118)).toInt()
    var w119: Long = mask8(((((((v70 xor 125L) + 1L) + ((w103 xor 52L) + 204L)) + 51L) and 255L) xor 52L))
    c[(13L).toInt()] = (mask8(w119)).toInt()
    c[(14L).toInt()] = (mask8(251L)).toInt()
    var w121: Long = mask8(199L)
    c[(15L).toInt()] = (mask8(w121)).toInt()
    var t558: Long = (((b0[(402L).toInt()].toLong()) xor 16L) and (wrapperCond((((b0[(323L).toInt()].toLong()) and 7L) != 0L), wrapperRotl8I64(55L, (b0[(323L).toInt()].toLong())), 0L) or 45L))
    var t562: Long = (t558 or (wrapperCond((((b0[(323L).toInt()].toLong()) and 7L) != 0L), wrapperRotl8I64(55L, (b0[(323L).toInt()].toLong())), 0L) and 45L))
    c[(0L).toInt()] = (mask8((((((((((wrapperPow2((v6 xor 16L)) and 255L) and (((b0[(388L).toInt()].toLong()) and 159L) xor 46L)) xor 75L) + t562) + 60L) + ((w106 xor 68L) + 188L)) + 8L) and 255L) xor 68L))).toInt()
    c[(1L).toInt()] = (mask8(42L)).toInt()
    c[(2L).toInt()] = (mask8(((((wrapperRotl8I64(v85, 6L) xor 185L) + ((w108 xor 62L) xor 165L)) and 255L) xor 155L))).toInt()
    c[(3L).toInt()] = (mask8(((((((w109 xor 113L) + 66L) + wrapperFloorDiv((v34 xor 155L), 3L)) + 62L) and 255L) xor 241L))).toInt()
    c[(4L).toInt()] = (mask8(((w110 + 192L) and 255L))).toInt()
    c[(5L).toInt()] = (mask8(61L)).toInt()
    c[(6L).toInt()] = (mask8((((((w112 xor 77L) + 116L) + 45L) and 255L) xor 77L))).toInt()
    var t585: Long = ((((((((v5 xor 16L) + 2L) and 255L) xor 56L) xor ((((b0[(125L).toInt()].toLong()) + 131L) and 201L) xor 129L)) xor 158L) + ((((w113 xor 89L) xor 70L) xor 55L) xor 227L)) and 255L)
    c[(7L).toInt()] = (mask8((t585 xor 203L))).toInt()
    c[(8L).toInt()] = (mask8((((((w114 xor 71L) + 86L) + 52L) and 255L) xor 71L))).toInt()
    c[(9L).toInt()] = (mask8(143L)).toInt()
    c[(10L).toInt()] = (mask8((((((w116 xor 99L) + 102L) + 16L) and 255L) xor 99L))).toInt()
    c[(11L).toInt()] = (mask8(225L)).toInt()
    c[(12L).toInt()] = (mask8((((((w118 xor 27L) + 201L) + 42L) and 255L) xor 155L))).toInt()
    c[(13L).toInt()] = (mask8(((((((w119 xor 52L) + 196L) + ((v30 xor 16L) + 240L)) + 89L) and 255L) xor 52L))).toInt()
    c[(14L).toInt()] = (mask8(42L)).toInt()
    c[(15L).toInt()] = (mask8((((((((((v68 and 32L) xor (t329 and 198L)) xor 89L) xor 89L) + 119L) + ((w121 xor 10L) + 246L)) + 19L) and 255L) xor 138L))).toInt()
    for (i in 0 until 319) state[i] = b[i] and 0xFF
    for (i in 0 until 128) tables[i] = b[320 + i] and 0xFF
    return IntArray(16) { c[it] and 0xFF }
}

internal fun wrapperXcyc(data: IntArray, mask: IntArray): IntArray {
    val out = IntArray(data.size)
    val mlen = mask.size
    for (i in data.indices) out[i] = (data[i] xor mask[i % mlen]) and 0xFF
    return out
}

internal fun wrapperXcyc(data: ByteArray, mask: IntArray): ByteArray =
    wrapperToBytes(wrapperXcyc(wrapperToInts(data), mask))

internal fun wrapperXcyc(data: ByteArray, mask: ByteArray): ByteArray {
    val out = ByteArray(data.size)
    val mlen = mask.size
    for (i in data.indices) out[i] = (data[i].toInt() xor mask[i % mlen].toInt()).toByte()
    return out
}

internal fun wrapperMixStageC(buf16: IntArray): IntArray {
    val buf = buf16.copyOf()
    val m = wrapperMCA80
    for (step in 0 until 256) {
        val r8 = step and 15
        val i1 = (step - 7) and 15
        val i2 = (step - 37) and 15
        val i3 = (step - 177) and 15
        buf[r8] = (
            buf[r8] xor wrapperRotl8(buf[i1] xor m[i1], 1) xor
                wrapperRotl8(buf[i2] xor m[i2], 6) xor
                wrapperRotl8(buf[i3] xor m[i3], 5)
            ) and 0xFF
    }
    return buf
}

internal fun wrapperMixStageC(buf16: ByteArray): ByteArray =
    wrapperToBytes(wrapperMixStageC(wrapperToInts(buf16)))

private fun wrapperReadBE32(b: ByteArray, off: Int): Long =
    ((b[off].toLong() and 0xFFL) shl 24) or
        ((b[off + 1].toLong() and 0xFFL) shl 16) or
        ((b[off + 2].toLong() and 0xFFL) shl 8) or
        (b[off + 3].toLong() and 0xFFL)

private fun wrapperReadBE64(b: ByteArray, off: Int): Long =
    ((b[off].toLong() and 0xFFL) shl 56) or
        ((b[off + 1].toLong() and 0xFFL) shl 48) or
        ((b[off + 2].toLong() and 0xFFL) shl 40) or
        ((b[off + 3].toLong() and 0xFFL) shl 32) or
        ((b[off + 4].toLong() and 0xFFL) shl 24) or
        ((b[off + 5].toLong() and 0xFFL) shl 16) or
        ((b[off + 6].toLong() and 0xFFL) shl 8) or
        (b[off + 7].toLong() and 0xFFL)

private fun wrapperMd5(data: ByteArray): ByteArray = MessageDigest.getInstance("MD5").digest(data)
private fun wrapperSha1(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-1").digest(data)

internal fun wrapperParseRecords(plain: ByteArray): WrapperFields {
    if (plain.size < 12) throw WrapperDecodeException("payload too short")
    val ver = wrapperReadBE32(plain, 0)
    val magic = wrapperReadBE32(plain, 4)
    val area = wrapperReadBE32(plain, 8)
    if (ver != 1L || magic != 0x30392033L || 12L + area > plain.size.toLong()) {
        throw WrapperDecodeException("invalid payload header: ver=$ver, magic=0x${magic.toString(16)}, area=$area")
    }
    val recs = HashMap<Long, ByteArray>()
    var off = 12
    val end = 12 + area.toInt()
    while (off < end) {
        if (off + 8 > end) throw WrapperDecodeException("truncated record header")
        val tag = wrapperReadBE32(plain, off)
        val ln = wrapperReadBE32(plain, off + 4)
        off += 8
        if (off.toLong() + ln > end.toLong()) {
            throw WrapperDecodeException("truncated record body for tag 0x${tag.toString(16)}")
        }
        if (ln > Int.MAX_VALUE.toLong()) throw WrapperDecodeException("record body too large")
        val len = ln.toInt()
        recs[tag] = plain.copyOfRange(off, off + len)
        off += len
    }
    val f1Raw = recs[0x34203837L]
    if (f1Raw == null || f1Raw.size != 8) throw WrapperDecodeException("missing or invalid f1 record")
    val f2 = recs[0x20356520L]
    val f3 = recs[0x63332035L]
    val f4 = recs[0x320A3030L]
    val f5 = recs[0x8F72B01CL]
    if (f2 == null || f3 == null || f4 == null || f5 == null) {
        throw WrapperDecodeException("missing required container TLV record")
    }
    return WrapperFields(wrapperReadBE64(f1Raw, 0), f2, f3, f4, f5)
}

internal fun wrapperRunFlow(sampleBytes: ByteArray, aid: String): WrapperFields {
    if (sampleBytes.size < 8 + 16 + 16 + 20) throw WrapperDecodeException("sample packet too short")
    val ver = wrapperReadBE32(sampleBytes, 0)
    val plenU = wrapperReadBE32(sampleBytes, 4)
    if (ver != 1L || 8L + plenU + 16L + 20L >= sampleBytes.size.toLong()) {
        throw WrapperDecodeException("invalid packet header: ver=$ver, prefix_len=$plenU")
    }
    val plen = plenU.toInt()
    if (18 + plen > wrapperTPre.size || 26 + plen > wrapperTPre.size) {
        throw WrapperDecodeException("prefix length $plen exceeds work buffer")
    }
    val prefix = sampleBytes.copyOfRange(8, 8 + plen)
    val iv = sampleBytes.copyOfRange(8 + plen, 8 + plen + 16)
    val ct = sampleBytes.copyOfRange(8 + plen + 16, sampleBytes.size - 20)
    val tail = sampleBytes.copyOfRange(sampleBytes.size - 20, sampleBytes.size)
    if (ct.isEmpty() || ct.size % 16 != 0) {
        throw WrapperDecodeException("ciphertext length ${ct.size} is not a multiple of 16")
    }

    val v = wrapperVFromAID(aid)
    val buf = wrapperTPre.copyOf()
    for (i in 0 until 18) buf[i] = (buf[i] xor (v[i].toInt() and 0xFF)) and 0xFF
    for (i in prefix.indices) buf[18 + i] = (buf[18 + i] xor (prefix[i].toInt() and 0xFF)) and 0xFF
    for (i in 0 until 26) buf[i] = (buf[i] xor wrapperMask26[i]) and 0xFF
    var state = wrapperInitState(buf, 26 + plen, wrapperA2, wrapperB2, wrapperC2, 319)
    state = wrapperDiffuseState(state, 1276)
    val tables = wrapperTablesInit.copyOf()

    val beforeFT = wrapperMutateB(state, tables)
    val ft = wrapperFoldTables(beforeFT, tables)
    val folded = wrapperFoldStatePlus83(ft, state)
    val mix16 = wrapperMixStageC(folded)

    mix16.copyInto(buf, 0, 0, 16)
    val md5_1 = wrapperMd5(wrapperToBytes(wrapperXcyc(buf.copyOfRange(0, 255), wrapperMCA80)))
    val cb80_2 = wrapperXcyc(wrapperXcyc(wrapperToInts(md5_1), wrapperMCA80), wrapperM5FCF0)
    val cb80_3 = wrapperXcyc(cb80_2, wrapperM5FFD8)

    val ca50In = wrapperP1 + wrapperXcyc(cb80_3, wrapperMCA80) + wrapperP2
    val ca50 = wrapperMd5(wrapperToBytes(ca50In))

    val s1 = wrapperSha1(sampleBytes.copyOfRange(4, sampleBytes.size - 20))
    val encHead = wrapperAesEncryptBlock(ca50, s1.copyOfRange(0, 16))
    val expectedTail = encHead + s1.copyOfRange(16, 20)
    if (!expectedTail.contentEquals(tail)) throw WrapperDecodeException("tail verification failed")

    val ca60 = wrapperDeriveCA60(wrapperToBytes(cb80_2))
    val rawBuf = wrapperXformCT(ca60, iv, ct)
    val plain = wrapperXcyc(rawBuf, wrapperM1Out)
    return wrapperParseRecords(plain)
}
