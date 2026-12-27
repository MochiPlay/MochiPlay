package dev.mochiplay.applemusic.account

import dev.mochiplay.applemusic.internal.crypto.AmEncoding
import dev.mochiplay.applemusic.internal.http.AmHttpClient
import dev.mochiplay.applemusic.internal.http.AmRequest
import dev.mochiplay.applemusic.internal.http.RequestOptions
import dev.mochiplay.applemusic.internal.plist.PlistCodec
import dev.mochiplay.applemusic.internal.plist.PlistValue
import java.io.ByteArrayInputStream
import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

const val sapInitialPacketLen: Int = 354
const val sapReplyLen: Int = 1428
const val sapMaterialLen: Int = 1248
const val sapTicketOffset: Int = 1269
const val sapProfileCertLen: Int = 256
const val sapMinBlob: Int = 448
const val sapMaxBlob: Int = 464

/** Best-effort registration probe real Android clients send before fetching the SAP setup certificate. */
const val xpRegisterURL: String = "https://xp.apple.com/register"
const val xpRegisterTimeoutMs: Long = 3000L

/** Random material for establishing a SAP session. */
class SapEntropy(
    val initial: ByteArray,   // 104B
    val profile: ByteArray,   // 33B
    val certificate: ByteArray, // 16B non-zero
)
typealias sapEntropy = SapEntropy

/** Generates fresh cryptographic entropy for a SAP session. */
fun randomSAPEntropy(secureRandom: SecureRandom = SecureRandom()): SapEntropy {
    val initB = ByteArray(104)
    val profB = ByteArray(33)
    val certB = ByteArray(16)
    secureRandom.nextBytes(initB)
    secureRandom.nextBytes(profB)
    secureRandom.nextBytes(certB)
    for (i in certB.indices) {
        while (certB[i] == 0.toByte()) certB[i] = secureRandom.nextInt(256).toByte()
    }
    return SapEntropy(initB, profB, certB)
}

/** Modulus and 8-byte key identifier from Apple's SAP certificate container. */
class SapCertificateParams(val modulus: ByteArray, val identifier: ByteArray)
typealias sapCertificateParams = SapCertificateParams

private fun bigIntFixed(value: BigInteger, size: Int): ByteArray {
    val raw = value.toByteArray()
    val src = if (raw.size > size && raw[0] == 0.toByte()) raw.copyOfRange(raw.size - size, raw.size) else raw
    require(src.size <= size) { "auth: integer does not fit in $size bytes" }
    val out = ByteArray(size)
    src.copyInto(out, size - src.size)
    return out
}

/** Extracts the RSA-2048 modulus and 8-byte serial identifier from the SAP cert container. */
fun parseSAPCertificate(data: ByteArray): SapCertificateParams {
    if (data.size < 6 || data[0].adiU8() != 1) throw IllegalArgumentException("auth: unsupported SAP certificate container")
    val count = data[1].adiU8()
    if (count == 0 || count > 8) throw IllegalArgumentException("auth: unsupported SAP certificate count")
    var off = 2
    var leafDER: ByteArray? = null
    for (i in 0 until count) {
        if (data.size - off < 4) throw IllegalArgumentException("auth: truncated SAP certificate length")
        val n = adiReadU32BE(data, off).toLong()
        off += 4
        if (n == 0L || n > (data.size - off).toLong()) throw IllegalArgumentException("auth: truncated SAP certificate data")
        leafDER = data.copyOfRange(off, off + n.toInt())
        off += n.toInt()
    }
    val cert = try {
        CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(leafDER)) as X509Certificate
    } catch (e: Exception) {
        throw IllegalArgumentException("auth: parse SAP leaf cert: ${e.message}", e)
    }
    val pub = cert.publicKey as? RSAPublicKey
        ?: throw IllegalArgumentException("auth: SAP certificate must be RSA-2048 with e=65537")
    if (pub.publicExponent != BigInteger.valueOf(65537) || pub.modulus.bitLength() != 2048) {
        throw IllegalArgumentException("auth: SAP certificate must be RSA-2048 with e=65537")
    }
    val mod = bigIntFixed(pub.modulus, 256)
    val serialRaw = cert.serialNumber.toByteArray()
    val serial = if (serialRaw.size > 1 && serialRaw[0] == 0.toByte()) serialRaw.copyOfRange(1, serialRaw.size) else serialRaw
    val id = ByteArray(8)
    if (serial.size >= 8) serial.copyInto(id, 0, 0, 8) else serial.copyInto(id, 8 - serial.size, 0, serial.size)
    return SapCertificateParams(mod, id)
}

fun mgf1SHA1(seed: ByteArray, length: Int): ByteArray {
    val md = MessageDigest.getInstance("SHA-1")
    val out = java.io.ByteArrayOutputStream(length + 20)
    var c = 0u
    while (out.size() < length) {
        md.reset()
        md.update(seed)
        md.update(byteArrayOf((c shr 24).toByte(), (c shr 16).toByte(), (c shr 8).toByte(), c.toByte()))
        out.write(md.digest())
        c += 1u
    }
    return out.toByteArray().copyOfRange(0, length)
}

/** Raw RSA-OAEP (SHA-1, empty label) encoding into a 256-byte block with a zero leading byte. */
fun encodeInitialOAEP(msg: ByteArray, seed: ByteArray): ByteArray {
    if (msg.size > 214 || seed.size != 20) throw IllegalArgumentException("auth: OAEP expects msg<=214B and seed=20B")
    val labelHash = MessageDigest.getInstance("SHA-1").digest(ByteArray(0))
    val db = ByteArray(235)
    labelHash.copyInto(db, 0, 0, 20)
    db[db.size - msg.size - 1] = 1
    msg.copyInto(db, db.size - msg.size)
    val dbMask = mgf1SHA1(seed, db.size)
    for (i in db.indices) db[i] = (db[i].adiU8() xor dbMask[i].adiU8()).toByte()
    val seedMask = mgf1SHA1(db, 20)
    val out = ByteArray(256)
    for (i in 0 until 20) out[1 + i] = (seed[i].adiU8() xor seedMask[i].adiU8()).toByte()
    db.copyInto(out, 21)
    return out
}

/** Raw RSA public operation with e = 65537 over a fixed-size modulus. */
fun rsaPublicRaw(block: ByteArray, modulus: ByteArray): ByteArray {
    val m = BigInteger(1, block)
    val n = BigInteger(1, modulus)
    if (m >= n) throw IllegalArgumentException("auth: RSA input >= modulus")
    val c = m.modPow(BigInteger.valueOf(65537), n)
    return bigIntFixed(c, modulus.size)
}

/** AES-128-CBC-like encryption of the 48-byte initial SAP payload. */
fun encryptInitialPayload(
    loaderKey: ByteArray,
    payloadNonce: ByteArray,
    padding: ByteArray,
    transportKey: ByteArray,
    iv: ByteArray,
    deviceType: UInt,
): ByteArray {
    require(loaderKey.size == 16 && payloadNonce.size == 16 && padding.size >= 11 && iv.size >= 16) {
        "auth: invalid SAP initial payload inputs"
    }
    val pt = ByteArray(48)
    pt[0] = 2
    adiWriteU32BE(pt, 1, deviceType)
    loaderKey.copyInto(pt, 5, 0, 16)
    payloadNonce.copyInto(pt, 21, 0, 16)
    padding.copyInto(pt, 37, 0, 11)
    var prev = iv.copyOfRange(0, 16)
    val ct = ByteArray(48)
    for (off in 0 until 48 step 16) {
        val blk = ByteArray(16) { i -> (pt[off + i].adiU8() xor prev[i].adiU8()).toByte() }
        prev = AdiAes.aesBlockEncrypt(transportKey, blk)
        prev.copyInto(ct, off)
    }
    return ct
}

/** Assembles the 354-byte initial sign-sap-setup-buffer payload. */
fun assembleInitialRequest(keyID: ByteArray, rsaBlock: ByteArray, iv: ByteArray, encrypted: ByteArray, authKey: ByteArray): ByteArray {
    require(keyID.size == 8 && rsaBlock.size == 256 && iv.size >= 16 && encrypted.size == 48) {
        "auth: invalid SAP initial request inputs"
    }
    val pkt = ByteArray(sapInitialPacketLen)
    pkt[0] = 1
    pkt[1] = 8
    keyID.copyInto(pkt, 2)
    rsaBlock.copyInto(pkt, 10)
    iv.copyInto(pkt, 266, 0, 16)
    pkt[285] = 48
    encrypted.copyInto(pkt, 286)
    val mac = Mac.getInstance("HmacSHA1")
    mac.init(SecretKeySpec(authKey, "HmacSHA1"))
    val tag = mac.doFinal(encrypted)
    tag.copyInto(pkt, 334)
    return pkt
}

// ---- SAP reply decoding & MAC key recovery ----

data class KeyStreamState(val first: UInt, val second: UInt, val third: UInt, val fourth: UInt)

/** Advances the SAP key-stream generator by one byte; returns (decodedByte, nextState). */
fun decodeKeyStreamByte(st: KeyStreamState, value: Int): Pair<Int, KeyStreamState> {
    val a = st.first; val b = st.second; val c = st.third; val d = st.fourth
    val coeffs = AccountTables.sapKeyStreamCoeffs
    val mixed = a + value.toUInt() * coeffs[0] + coeffs[1]
    val reduced = mixed xor (mixed % 257u)
    val combined = reduced + b - c
    val fb = (combined xor d) + coeffs[2]
    val first = (b + fb + c - (d xor fb)) xor coeffs[3]
    val out = value xor (a.toInt() and 0xFF)
    return out to KeyStreamState(first, (b + fb) xor first, (c xor fb) - first, (d xor fb) - first)
}

/** Decrypts the 1248-byte SAP key material (stream unmask, feedback stream, AES-CBC with masks). */
fun decodeSAPKeyMaterial(data: ByteArray, loaderKey: ByteArray, iv: ByteArray, inputMask: ByteArray, outputMask: ByteArray): ByteArray {
    require(data.size == sapMaterialLen) { "auth: expected ${sapMaterialLen}B SAP key material, got ${data.size}" }
    require(iv.size >= 16 && inputMask.size >= 16 && outputMask.size >= 16) { "auth: expected 16B SAP masks" }
    val initSt = KeyStreamState(
        AccountTables.sapInitialKeyStream[0], AccountTables.sapInitialKeyStream[1],
        AccountTables.sapInitialKeyStream[2], AccountTables.sapInitialKeyStream[3],
    )
    var st = initSt
    val staged = ByteArray(sapMaterialLen)
    val materialMask = AccountTables.sapKeyMaterialMask
    for (i in data.indices) {
        val unmasked = data[i].adiU8() xor materialMask[i % 16].adiU8()
        val (out, next) = decodeKeyStreamByte(st, unmasked)
        staged[i] = out.toByte()
        st = next
    }
    st = initSt
    var prev = iv.copyOfRange(0, 16)
    val out = ByteArray(sapMaterialLen)
    for (off in 0 until sapMaterialLen step 16) {
        val ct = ByteArray(16)
        for (i in 0 until 16) {
            val dec = staged[off + i].adiU8() xor (st.first.toInt() and 0xFF)
            st = decodeKeyStreamByte(st, dec).second
            ct[i] = (dec xor inputMask[i].adiU8()).toByte()
        }
        val pt = AdiAes.aesBlockDecrypt(loaderKey, ct)
        for (i in 0 until 16) {
            out[off + i] = (pt[i].adiU8() xor prev[i].adiU8() xor outputMask[i].adiU8()).toByte()
        }
        prev = ct
    }
    return out
}

class SapMaterialFields(val small: Array<ByteArray>, val large: Array<ByteArray>, val final: ByteArray)
typealias sapMaterialFields = SapMaterialFields

/** Parses the masked 16/576/16 SAP material field framing. */
fun parseSAPMaterialFields(material: ByteArray, posMask: ByteArray): SapMaterialFields {
    require(posMask.size >= 16) { "auth: expected 16B position mask" }
    var off = 0
    fun readByte(): Int {
        if (off >= material.size) throw IllegalArgumentException("auth: truncated SAP material field")
        val v = material[off].adiU8() xor posMask[off % 16].adiU8()
        off++
        return v
    }
    fun readField(want: Int): ByteArray {
        if (off + 4 > material.size) throw IllegalArgumentException("auth: truncated SAP material field")
        var n = 0u
        for (i in 0 until 4) n = (n shl 8) or readByte().toUInt()
        if (n.toULong() != want.toULong() || off + want > material.size) {
            throw IllegalArgumentException("auth: unexpected SAP material field length $n (want $want)")
        }
        val buf = ByteArray(want)
        for (i in 0 until want) buf[i] = readByte().toByte()
        return buf
    }
    val small = Array(3) { readField(16) }
    val large = Array(2) { readField(576) }
    val final = readField(16)
    while (off < material.size) {
        if (readByte() != 0) throw IllegalArgumentException("auth: SAP material tail is not zero padded")
    }
    return SapMaterialFields(small, large, final)
}

fun sapMixColumns16(block: ByteArray): ByteArray {
    require(block.size >= 16) { "auth: expected 16B block" }
    val out = ByteArray(16)
    for (base in 0 until 16 step 4) {
        for (row in 0 until 4) {
            out[base + row] = (AdiAes.aesMultiply(block[base + row].adiU8(), 2) xor
                AdiAes.aesMultiply(block[base + (row + 1) % 4].adiU8(), 3) xor
                block[base + (row + 2) % 4].adiU8() xor
                block[base + (row + 3) % 4].adiU8()).toByte()
        }
    }
    return out
}

/** Recovers the 16-byte SAP MAC key from the 576-byte protected MAC field. */
fun recoverSAPMacKey(field: ByteArray): ByteArray {
    require(field.size == 576) { "auth: expected 576B SAP MAC field" }
    val decoder = AccountTables.sapDecoderConstants
    val divisors = AccountTables.sapMacDivisors
    val widths = AccountTables.sapMacWidths
    // Control program + pair sums
    val prog = Array(16) { IntArray(11) }
    for (idx in 0 until 44) {
        val src = if (idx >= 32) 192 + idx - 32 else 224 + idx
        val value = field[src].adiU8() xor field[48 + idx % 16].adiU8()
        val divBase = (idx / 16) * 4
        for (digit in 0 until 4) {
            val div = divisors[divBase + digit].adiU8()
            prog[4 * (idx % 4) + digit][idx / 4] = widths[(value % div) and 3].adiU8()
        }
    }
    val seed = (field[193].adiU8() xor field[49].adiU8()) and 15
    for (col in 0 until 11) {
        var cost = 0
        for (row in 0 until 16) cost += prog[row][col]
        var row = seed
        while (cost > 32) {
            cost -= prog[row][col] - 1
            prog[row][col] = 1
            row = (row + 5) and 15
        }
    }

    val pairMasksBase = 596
    val pool = ByteArray(576)
    val pairSources = AccountTables.sapPairSources
    val pairOutputs = AccountTables.sapPairOutputs
    val pairPermutation = AccountTables.sapPairPermutation
    for (stage in 0 until 9) {
        var cursor = 0
        for (row in 0 until 16) {
            val width = prog[row][stage + 1]
            var value = 0x66
            for (b in 0 until width) {
                value = value xor field[pairSources[stage] + cursor + b].adiU8() xor
                    decoder[pairMasksBase + 256 * stage + 16 * row + ((cursor + b) and 15)].adiU8()
            }
            pool[pairOutputs[stage] + 2 * pairPermutation[row].adiU8() + 1] = value.toByte()
            cursor += width
        }
    }

    // Raw round words
    val words = ByteArray(144)
    val rawSources = AccountTables.sapMacRawSources
    for (r in 0 until 9) {
        for (w in 0 until 4) {
            val srcBase = rawSources[r * 4 + w]
            for (b in 0 until 4) {
                words[16 * r + 4 * w + b] = (field[srcBase + b].adiU8() xor
                    field[208 + 4 * ((r + w) % 4) + b].adiU8() xor decoder[48 + b].adiU8()).toByte()
            }
        }
    }

    // Parse 8 MacRounds from sapDecoderConstants[52:596]
    val observed = Array(8) { ByteArray(4) }
    var cursor = 52
    val macPairs = AccountTables.sapMacPairs
    val macRows = AccountTables.sapMacRows
    val macOffsets = AccountTables.sapMacOffsets
    for (r in 0 until 8) {
        val wordCols = Array(4) { ByteArray(8) }
        for (i in 0 until 4) {
            decoder.copyInto(wordCols[i], 0, cursor, cursor + 8)
            cursor += 8
        }
        val pairCols = Array(4) { ByteArray(8) }
        for (i in 0 until 4) {
            decoder.copyInto(pairCols[i], 0, cursor, cursor + 8)
            cursor += 8
        }
        val constStart = cursor
        cursor += 4
        val trans = ByteArray(16)
        for (b in 0 until 4) {
            trans[b] = AdiAes.applyLinear(wordCols[b], words[16 * (8 - r) + 4 + b].adiU8()).toByte()
        }
        val mixed = sapMixColumns16(trans)
        for (b in 0 until 4) observed[r][b] = (mixed[b].adiU8() xor decoder[constStart + b].adiU8()).toByte()
        for (j in 0 until 4) {
            val addr = macOffsets[r] + 2 * macPairs[j].adiU8()
            val total = (pool[addr].adiU8() + pool[addr + 1].adiU8()) and 0xFF
            val rowIdx = macRows[j].adiU8()
            observed[r][rowIdx] = (observed[r][rowIdx].adiU8() xor AdiAes.applyLinear(pairCols[j], total)).toByte()
        }
    }

    // Recover AES-128 key from observed second words of round keys 9..2
    val second = Array(10) { ByteArray(4) }
    for (i in 0 until 8) second[9 - i] = observed[i]
    val first = Array(10) { ByteArray(4) }
    for (r in 3 until 10) {
        for (b in 0 until 4) first[r][b] = (second[r][b].adiU8() xor second[r - 1][b].adiU8()).toByte()
    }
    val invSbox = AccountTables.sapAESInvSBox
    val rcon = AccountTables.sapMacRcon
    fun lastWord(r: Int): ByteArray {
        val diff = ByteArray(4)
        for (b in 0 until 4) diff[b] = (first[r + 1][b].adiU8() xor first[r][b].adiU8()).toByte()
        return byteArrayOf(
            invSbox[diff[3].adiU8()],
            invSbox[diff[0].adiU8() xor rcon[r + 1].adiU8()],
            invSbox[diff[1].adiU8()],
            invSbox[diff[2].adiU8()],
        )
    }
    val last3 = lastWord(3)
    val last4 = lastWord(4)
    var cur = ByteArray(16)
    for (b in 0 until 4) {
        cur[b] = first[4][b]
        cur[4 + b] = second[4][b]
        cur[8 + b] = (last4[b].adiU8() xor last3[b].adiU8()).toByte()
        cur[12 + b] = last4[b]
    }
    val sbox = AccountTables.sapAESSBox
    for (r in 4 downTo 1) {
        val prev = ByteArray(16)
        for (b in 4 until 16) prev[b] = (cur[b].adiU8() xor cur[b - 4].adiU8()).toByte()
        val trans = byteArrayOf(
            (sbox[prev[13].adiU8()].adiU8() xor rcon[r].adiU8()).toByte(),
            sbox[prev[14].adiU8()],
            sbox[prev[15].adiU8()],
            sbox[prev[12].adiU8()],
        )
        for (b in 0 until 4) prev[b] = (cur[b].adiU8() xor trans[b].adiU8()).toByte()
        cur = prev
    }
    val sched = AdiAes.expandAES128Key(cur)
    for (i in 0 until 8) {
        for (b in 0 until 4) {
            if (observed[i][b] != sched[9 - i][4 + b]) {
                throw IllegalArgumentException("auth: SAP material does not form valid AES-128 key schedule")
            }
        }
    }
    return cur
}

/** Builds the 448/464-byte SAP session blob embedded in X-Apple-ActionSignature values. */
fun makeSAPSessionBlob(
    cert256: ByteArray,
    profileInfo: ByteArray,
    profileKey: ByteArray,
    serverTicket: ByteArray,
    deviceType: UInt,
): ByteArray {
    require(cert256.size == sapProfileCertLen && profileInfo.size in 16..32 && profileKey.size == 16 && serverTicket.size == 159) {
        "auth: invalid SAP session blob inputs"
    }
    val size = (432 + profileInfo.size + 15) and 15.inv()
    val out = ByteArray(size)
    var cur = 0
    fun putU32(v: UInt) {
        adiWriteU32BE(out, cur, v)
        cur += 4
    }
    fun putBytes(b: ByteArray) {
        b.copyInto(out, cur)
        cur += b.size
    }
    out[cur++] = 3
    putU32(deviceType)
    putU32(cert256.size.toUInt())
    putBytes(cert256)
    putU32(profileInfo.size.toUInt())
    val encHead = AdiAes.aesBlockEncrypt(profileKey, profileInfo.copyOfRange(0, 16))
    putBytes(encHead)
    putBytes(profileInfo.copyOfRange(16, profileInfo.size))
    putU32(serverTicket.size.toUInt())
    putBytes(serverTicket)
    return out
}

/** Manages the FairPlay SAP handshake and X-Apple-ActionSignature generation. */
class SAPSession internal constructor(
    private val deviceType: UInt,
    private val identifier: ByteArray,
    private val loader: ByteArray,
    private val setupNonce: ByteArray,
    private val profile: ByteArray,
    private val certificate: ByteArray,
    private val request: ByteArray,
) {
    private var macKey: ByteArray? = null
    private var blob: ByteArray? = null

    /** Returns a copy of the 354-byte initial sign-sap-setup-buffer payload. */
    fun request(): ByteArray = request.copyOf()
    fun Request(): ByteArray = request()

    /** True once [finish] has succeeded and [sign] can be called. */
    fun ready(): Boolean = blob?.isNotEmpty() == true
    fun Ready(): Boolean = ready()

    /** Completes the SAP handshake with the 1428-byte sign-sap-setup reply. */
    fun finish(reply: ByteArray) {
        if (ready()) throw IllegalStateException("auth: SAP session already established")
        if (reply.size != sapReplyLen || reply[0].adiU8() != 2 || reply[17].adiU8() != 0 ||
            reply[18].adiU8() != 0 || reply[19].adiU8() != 4 || reply[20].adiU8() != 0xE0) {
            throw IllegalArgumentException("auth: unsupported SAP setup reply framing")
        }
        val decoder = AccountTables.sapDecoderConstants
        val logical = decodeSAPKeyMaterial(
            reply.copyOfRange(21, 21 + sapMaterialLen),
            loader,
            reply.copyOfRange(1, 17),
            decoder.copyOfRange(0, 16),
            decoder.copyOfRange(16, 32),
        )
        val fields = parseSAPMaterialFields(logical, decoder.copyOfRange(32, 48))
        if (!adiConstantTimeEquals(fields.final, setupNonce)) {
            throw IllegalArgumentException("auth: SAP reply does not match setup nonce")
        }
        val mk = recoverSAPMacKey(fields.large[1])
        val newBlob = makeSAPSessionBlob(
            certificate, profile, fields.small[2], reply.copyOfRange(sapTicketOffset, reply.size), deviceType,
        )
        macKey = mk
        blob = newBlob
    }
    fun Finish(reply: ByteArray) = finish(reply)

    /** Computes raw X-Apple-ActionSignature bytes for body with a fresh random 16-byte nonce. */
    fun sign(body: ByteArray): ByteArray {
        val nonce = ByteArray(16)
        SecureRandom().nextBytes(nonce)
        return signWithNonce(body, nonce)
    }
    fun Sign(body: ByteArray): ByteArray = sign(body)

    /** Deterministic X-Apple-ActionSignature bytes for body and a 16-byte nonce. */
    fun signWithNonce(body: ByteArray, nonce: ByteArray): ByteArray {
        val key = macKey ?: throw IllegalStateException("auth: SAP session not established")
        val sessionBlob = blob ?: throw IllegalStateException("auth: SAP session not established")
        return signSAPRequest(key, nonce, sessionBlob, body)
    }
    fun SignWithNonce(body: ByteArray, nonce: ByteArray): ByteArray = signWithNonce(body, nonce)

    /** Convenience helper returning base64(Sign(body)). */
    fun base64Sign(body: ByteArray): String = AmEncoding.base64Encode(sign(body))
    fun Base64Sign(body: ByteArray): String = base64Sign(body)
}

/** Computes a SAP request signature from raw session material. */
fun signSAPRequest(sessionKey: ByteArray, nonce: ByteArray, sessionBlob: ByteArray, body: ByteArray): ByteArray {
    if (sessionKey.size != 16 || nonce.size != 16) throw IllegalArgumentException("auth: SAP session key and nonce must be 16 bytes")
    if (sessionBlob.size != sapMinBlob && sessionBlob.size != sapMaxBlob) {
        throw IllegalArgumentException("auth: unsupported SAP session blob length")
    }
    if (body.size > (1 shl 20)) throw IllegalArgumentException("auth: SAP request body too large")
    val md = MessageDigest.getInstance("SHA-1")
    md.update(sessionBlob)
    md.update(body)
    val msg = ByteArray(32)
    md.digest().copyInto(msg, 0, 0, 20)

    var prev = nonce.copyOf()
    for (off in 0 until 32 step 16) {
        val blk = ByteArray(16) { i -> (prev[i].adiU8() xor msg[off + i].adiU8()).toByte() }
        prev = AdiAes.aesBlockDecrypt(sessionKey, blk)
    }

    val out = ByteArray(1 + 16 + 16 + 4 + sessionBlob.size)
    out[0] = 2
    nonce.copyInto(out, 1)
    prev.copyInto(out, 17)
    adiWriteU32BE(out, 33, sessionBlob.size.toUInt())
    sessionBlob.copyInto(out, 37)
    return out
}

/** Initializes a SAP handshake from Apple's sign-sap-setup-cert container. */
fun newSAPSession(certContainer: ByteArray, entropy: SapEntropy?, deviceType: UInt): SAPSession {
    val dt = if (deviceType == 0u) 66u else deviceType
    val ent = entropy ?: randomSAPEntropy()
    if (ent.initial.size != 104 || ent.profile.size != 33) throw IllegalArgumentException("auth: invalid SAP entropy lengths")
    val params = parseSAPCertificate(certContainer)

    val loader = ent.initial.copyOfRange(56, 72)
    val setupNonce = ent.initial.copyOfRange(72, 88)
    val profLen = 16 + (ent.profile[32].adiU8() % 17)
    val profileInfo = ent.profile.copyOfRange(0, profLen)
    val pattern = AccountTables.sapProfilePattern
    val profCert = ByteArray(sapProfileCertLen) { pattern[it % pattern.size] }

    val oaep = encodeInitialOAEP(ent.initial.copyOfRange(0, 36), ent.initial.copyOfRange(36, 56))
    val rsaBlk = rsaPublicRaw(oaep, params.modulus)
    val ct = encryptInitialPayload(
        loader, setupNonce, AccountTables.sapPayloadPadding, ent.initial.copyOfRange(0, 16),
        ent.initial.copyOfRange(88, 104), dt,
    )
    val req = assembleInitialRequest(params.identifier, rsaBlk, ent.initial.copyOfRange(88, 104), ct, ent.initial.copyOfRange(16, 36))
    return SAPSession(dt, params.identifier, loader, setupNonce, profileInfo, profCert, req)
}

fun NewSAPSession(certContainer: ByteArray, entropy: SapEntropy?, deviceType: UInt): SAPSession =
    newSAPSession(certContainer, entropy, deviceType)

// ---- HTTP binding without adding another HTTP stack ----

/** One transport-neutral SAP request. */
data class SapHttpRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val body: ByteArray? = null,
)

/** One transport-neutral SAP response (body buffered). */
class SapHttpResponse(val status: Int, val body: ByteArray)

/** Small request-callback transport the SAP flow needs: plain GET/POST returning status + bytes. */
fun interface SapHttpTransport {
    suspend fun send(request: SapHttpRequest): SapHttpResponse
}

private fun extractSapBytesField(body: ByteArray, field: String): ByteArray {
    val decoded: PlistValue? = try {
        PlistCodec.decode(body)
    } catch (_: Exception) {
        null
    }
    if (decoded is PlistValue.Dict) {
        return decoded.bytes(field) ?: throw IllegalArgumentException("auth: SAP reply missing $field")
    }
    val json = try {
        Json.parseToJsonElement(body.decodeToString()) as? JsonObject
    } catch (_: IllegalArgumentException) {
        null
    } ?: throw IllegalArgumentException("auth: decode SAP reply failed")
    val prim = (json[field] as? JsonPrimitive)?.takeIf { it.isString }
        ?: throw IllegalArgumentException("auth: SAP reply missing $field")
    return try {
        AmEncoding.base64Decode(prim.content)
    } catch (e: IllegalArgumentException) {
        throw IllegalArgumentException("auth: decode SAP reply: ${e.message}", e)
    }
}

/**
 * Fetches the SAP setup certificate from bag, runs the handshake, and returns a ready SAPSession.
 * Requests go through [transport]; this function owns no HTTP implementation and the timeout
 * for the optional Android xp.apple.com/register probe is applied with [withTimeoutOrNull].
 */
suspend fun openSAPSession(
    transport: SapHttpTransport,
    bag: Map<String, Any?>,
    commonHeaders: Map<String, String>,
    platform: String = "android",
    deviceType: UInt = 66u,
): SAPSession {
    val plat = if (platform.isEmpty()) "android" else platform
    val contentType = when (plat) {
        "android" -> "application/x-apple-plist"
        "macos", "windows" -> "application/x-plist"
        else -> throw IllegalArgumentException("auth: unsupported SAP platform \"$platform\"")
    }
    val dt = if (deviceType == 0u) 66u else deviceType
    val certURL = bag["sign-sap-setup-cert"] as? String
    val setupURL = bag["sign-sap-setup"] as? String
    if (certURL.isNullOrEmpty() || setupURL.isNullOrEmpty()) throw IllegalArgumentException("auth: bag missing SAP setup endpoints")

    if (plat == "android") {
        try {
            withTimeoutOrNull(xpRegisterTimeoutMs) {
                try {
                    transport.send(SapHttpRequest("GET", xpRegisterURL, mapOf("User-Agent" to (commonHeaders["User-Agent"] ?: ""))))
                } catch (_: Exception) {
                }
            }
        } catch (_: Exception) {
        }
    }

    val certResp = transport.send(SapHttpRequest("GET", certURL, commonHeaders))
    if (certResp.status != 200) throw IllegalArgumentException("auth: SAP cert HTTP ${certResp.status}")
    val certRaw = extractSapBytesField(certResp.body, "sign-sap-setup-cert")

    val sess = newSAPSession(certRaw, null, dt)
    val setupBody = PlistCodec.encodeXml(
        PlistValue.Dict(mapOf("sign-sap-setup-buffer" to PlistValue.Data(sess.request()))),
    )
    val hdrs = commonHeaders.toMutableMap()
    hdrs["Content-Type"] = contentType
    val setupResp = transport.send(SapHttpRequest("POST", setupURL, hdrs, setupBody))
    if (setupResp.status != 200) throw IllegalArgumentException("auth: SAP setup HTTP ${setupResp.status}")
    val reply = extractSapBytesField(setupResp.body, "sign-sap-setup-buffer")
    sess.finish(reply)
    return sess
}

/**
 * Convenience binding onto the project's existing AmHttpClient. `sign=false` keeps the
 * project's store-signing hooks out of the SAP certificate/setup exchange; headers and
 * bytes otherwise pass through unchanged.
 */
suspend fun openSAPSession(
    http: AmHttpClient,
    bag: Map<String, Any?>,
    commonHeaders: Map<String, String>,
    platform: String = "android",
    deviceType: UInt = 66u,
): SAPSession {
    val transport = SapHttpTransport { req ->
        val response = http.execute(
            AmRequest(
                method = req.method,
                url = req.url,
                headers = req.headers,
                body = req.body,
                options = RequestOptions(followRedirects = true, sign = false, includeCookies = false, redactLogs = true),
            ),
        )
        try {
            SapHttpResponse(response.statusCode, response.readAllBytes())
        } finally {
            response.close()
        }
    }
    return openSAPSession(transport, bag, commonHeaders, platform, deviceType)
}
