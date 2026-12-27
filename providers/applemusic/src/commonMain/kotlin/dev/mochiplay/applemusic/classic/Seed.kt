package dev.mochiplay.applemusic.classic

import dev.mochiplay.applemusic.internal.platform.AmLock
import dev.mochiplay.applemusic.internal.platform.amAsciiBytes
import dev.mochiplay.applemusic.internal.platform.amHex
import dev.mochiplay.applemusic.internal.platform.amHexUpper
import dev.mochiplay.applemusic.internal.platform.amLatin1String
import dev.mochiplay.applemusic.internal.platform.amSynchronized

import dev.mochiplay.applemusic.internal.crypto.AmEncoding
import dev.mochiplay.applemusic.internal.platform.AmFile
import dev.mochiplay.applemusic.internal.platform.AmBigInt
import dev.mochiplay.applemusic.internal.platform.amBigIntFromHex
import dev.mochiplay.applemusic.internal.platform.amBigIntFromString
import dev.mochiplay.applemusic.internal.platform.amBigIntModPow
import dev.mochiplay.applemusic.internal.platform.amBigIntOf
import dev.mochiplay.applemusic.internal.platform.amBigIntPositive
import dev.mochiplay.applemusic.internal.platform.amBigIntToFixed
import dev.mochiplay.applemusic.internal.platform.amBigIntToUnsignedBytes
import dev.mochiplay.applemusic.internal.platform.amBigIntLow64
import dev.mochiplay.applemusic.internal.crypto.AmCrypto

private val descriptorMetaMask = 0x3A2623BB4DD32B71uL
private const val maxSeedCacheSize = 1024

/** AccountMaterial holds direct IC-Info.sids snapshot inputs. */
class AccountMaterial(val sids: ByteArray, val androidId: String, val mid60: ByteArray)

/** SeedAccountFields holds decoded (x16, C384, mid60) account fields. */
class SeedAccountFields(val x16: ByteArray, val context384: ByteArray, val mid60: ByteArray)

/** SeedContextOptions configures [newClassicSeedContext]. */
class SeedContextOptions(
    val accountMaterial: AccountMaterial? = null,
    val accountFields: SeedAccountFields? = null,
    val fallbackSeed: ByteArray? = null,
)

internal fun validateAccountMaterial(sids: ByteArray, androidId: String, mid60: ByteArray): AccountMaterial {
    if (mid60.size != 60) throw ClassicException("classic: mid60 must be 60 bytes, got ${mid60.size}")
    validateSIDSFraming(sids)
    return AccountMaterial(sids.copyOf(), androidId, mid60.copyOf())
}

internal fun validateAccountFields(x16: ByteArray, context384: ByteArray, mid60: ByteArray): SeedAccountFields {
    if (x16.size != 16) throw ClassicException("classic: x16 must be 16 bytes, got ${x16.size}")
    if (context384.size != 384) throw ClassicException("classic: context384 must be 384 bytes, got ${context384.size}")
    if (mid60.size != 60) throw ClassicException("classic: mid60 must be 60 bytes, got ${mid60.size}")
    return SeedAccountFields(x16.copyOf(), context384.copyOf(), mid60.copyOf())
}

/**
 * Holds instance-scoped Classic media seed inputs and a thread-safe cache.
 *
 * Kotlin counterpart of Go's `*classic.ClassicSeedContext`; thread-safe.
 */
class ClassicSeedContext {
    private val lock = AmLock()
    private var material: AccountMaterial? = null
    private var fields: SeedAccountFields? = null
    private var fallback: ByteArray? = null
    private var cache: HashMap<String, ByteArray> = HashMap()
    private var materialCache: HashMap<String, SeedAccountFields> = HashMap()

    internal fun bindFromOptions(opts: SeedContextOptions) {
        if (opts.accountMaterial != null) {
            material = validateAccountMaterial(opts.accountMaterial.sids, opts.accountMaterial.androidId, opts.accountMaterial.mid60)
        }
        if (opts.accountFields != null) {
            fields = validateAccountFields(opts.accountFields.x16, opts.accountFields.context384, opts.accountFields.mid60)
        }
        if (opts.fallbackSeed != null) {
            val raw = opts.fallbackSeed.copyOf()
            if (raw.size != 384 && raw.size != 512) {
                throw ClassicException("classic: fallback seed must be 384 bytes, got ${raw.size}")
            }
            fallback = raw.copyOf(384)
        }
    }

    /** HasAccountMaterial reports whether direct account material or decoded fields are bound. */
    fun hasAccountMaterial(): Boolean = amSynchronized(lock) { material != null || fields != null }

    /** FallbackSeed returns a copy of the configured fallback seed, if any. */
    fun fallbackSeed(): ByteArray? = amSynchronized(lock) { fallback?.copyOf() }

    /** SetFallbackSeed binds an explicit 384-byte (or 512-byte padded) fallback seed. */
    fun setFallbackSeed(seed: ByteArray) {
        if (seed.size != 384 && seed.size != 512) {
            throw ClassicException("classic: fallback seed must be 384 bytes, got ${seed.size}")
        }
        val copy = seed.copyOf(384)
        amSynchronized(lock) { fallback = copy }
    }

    /** SetAccountFields binds direct (x16, C384, mid60) account fields derived from h3. */
    fun setAccountFields(x16: ByteArray, context384: ByteArray, mid60: ByteArray) {
        val f = validateAccountFields(x16, context384, mid60)
        amSynchronized(lock) { fields = f }
    }

    /** SetAccountMaterial binds direct IC-Info.sids account material. */
    fun setAccountMaterial(sids: ByteArray, androidId: String, mid60: ByteArray) {
        val m = validateAccountMaterial(sids, androidId, mid60)
        amSynchronized(lock) { material = m }
    }

    /** BindSubKeyBag decrypts subKeyBag and binds its h3 record2 fields; returns whether full. */
    fun bindSubKeyBag(
        subkeybag: ByteArray, sbsyncPlain: ByteArray, dsid: ULong, mid18: ByteArray, androidId: String, mid60: ByteArray,
    ): Boolean {
        val result = decryptSubKeyBag(subkeybag, sbsyncPlain, dsid, mid18)
        val f = deriveH3AccountFields(result.h3, androidId) ?: return false
        setAccountFields(f.x16, f.c384, mid60)
        return true
    }

    /**
     * ResolveSeed returns the 384-byte seed for sinf2, preferring dynamic derivation.
     * Returns null when no material or fallback seed is configured.
     */
    fun resolveSeed(sinf2: ByteArray): ByteArray? {
        val (f, m, fb) = amSynchronized(lock) { Triple(fields, material, fallback) }
        if (f != null) {
            val meta = parseSinf2Metadata(sinf2)
            val md = AmCrypto.sha256Digest()
            md.update(f.x16)
            md.update(f.context384)
            md.update(f.mid60)
            val key = seedCacheKey("fields", md.digest(), seedMetaKey(meta.first, meta.second))
            val cached = amSynchronized(lock) { cache[key] }
            if (cached != null) return cached.copyOf()
            val seed = deriveSeed(f.x16, f.context384, f.mid60, meta.first, meta.second)
            amSynchronized(lock) {
                if (cache.size >= maxSeedCacheSize) cache = HashMap()
                cache[key] = seed.copyOf()
            }
            return seed
        }
        if (m != null) {
            val meta = parseSinf2Metadata(sinf2)
            val mh = sha256(m.sids)
            val androidBytes = m.androidId.encodeToByteArray()
            val mkey = seedCacheKey("material-fields", mh, androidBytes)
            var derived = amSynchronized(lock) { materialCache[mkey] }
            if (derived == null) {
                val af = deriveAccountFields(m.sids, m.androidId)
                derived = SeedAccountFields(af.first, af.second, ByteArray(0))
                amSynchronized(lock) { materialCache[mkey] = derived }
            }
            val key = seedCacheKey("sids", mh, androidBytes, sha256(m.mid60), seedMetaKey(meta.first, meta.second))
            val cached = amSynchronized(lock) { cache[key] }
            if (cached != null) return cached.copyOf()
            val seed = deriveSeed(derived.x16, derived.context384, m.mid60, meta.first, meta.second)
            amSynchronized(lock) {
                if (cache.size >= maxSeedCacheSize) cache = HashMap()
                cache[key] = seed.copyOf()
            }
            return seed
        }
        return fb?.copyOf()
    }
}

/** NewClassicSeedContext constructs an instance-scoped Classic seed context. */
fun newClassicSeedContext(opts: SeedContextOptions = SeedContextOptions()): ClassicSeedContext {
    val c = ClassicSeedContext()
    c.bindFromOptions(opts)
    return c
}

internal fun seedCacheKey(prefix: String, vararg parts: ByteArray): String {
    val md = AmCrypto.sha256Digest()
    md.update(prefix.encodeToByteArray())
    val lenBuf = ByteArray(8)
    for (p in parts) {
        lenBuf.putBe64(0, p.size.toULong())
        md.update(lenBuf)
        md.update(p)
    }
    return AmEncoding.toHex(md.digest())
}

internal fun seedMetaKey(meta10: ULong, meta18: ULong): ByteArray {
    val b = ByteArray(16)
    b.putBe64(0, meta10)
    b.putBe64(8, meta18)
    return b
}

internal fun bigIntLow64(v: AmBigInt?): ULong {
    if (v == null || v.signum() == 0) return 0uL
    var raw = v.abs().toByteArray()
    var start = 0
    while (start < raw.size - 1 && raw[start] == 0.toByte()) start++
    raw = raw.copyOfRange(start, raw.size)
    if (raw.size > 8) raw = raw.copyOfRange(raw.size - 8, raw.size)
    val pad = ByteArray(8)
    raw.copyInto(pad, 8 - raw.size)
    return pad.be64(0)
}

/** ParseSinf2Metadata returns (meta10_raw, meta18_raw) from a Classic sinf2 payload. */
fun parseSinf2Metadata(sinf2: ByteArray): Pair<ULong, ULong> {
    val data = sinf2
    var pos = findSinfBlock(data).pos
    if (pos < 0) pos = indexOfBytes(data, sinfBlockTag)
    if (pos < 0 || pos + 16 > data.size) {
        throw ClassicException("classic: sinf2 does not contain the 04 82 01 5c block")
    }
    val keyID = data.be32(pos + 12)
    val meta = parseSinf2DerMetadata(data)
    val isPKCS7 = meta.isPKCS7
    val userID = meta.userID
    var uid: ULong
    if (isPKCS7) {
        if (userID == null) throw ClassicException("classic: sinf2 PKCS#7 metadata is missing the user id integer")
        uid = bigIntLow64(userID)
    } else {
        if (userID != null) {
            uid = bigIntLow64(userID)
        } else {
            val values = LinkedHashSet<ULong>()
            val fourccs = listOf("avc1", "mp4a", "c608", "tx3g")
            var i = 0
            while (i + 6 <= data.size) {
                for (fc in fourccs) {
                    var match = true
                    for (k in 0 until 4) if (data[i + k].toInt() != fc[k].code) { match = false; break }
                    if (!match || i + 4 >= data.size || (data[i + 4].toInt() and 0xFF) != 0x02) continue
                    val n = data[i + 5].toInt() and 0xFF
                    if (n < 1 || n > 8 || i + 6 + n > data.size) continue
                    val pad = ByteArray(8)
                    data.copyInto(pad, 8 - n, i + 6, i + 6 + n)
                    values.add(pad.be64(0))
                    break
                }
                i++
            }
            if (values.size != 1) {
                throw ClassicException("classic: sinf2 must carry one track metadata user id integer, found ${values.size} distinct values")
            }
            uid = values.first()
        }
    }
    return (keyID.toULong() xor descriptorMetaMask) to (uid xor descriptorMetaMask)
}

/** DeriveSeedForAccountFields derives the 384-byte seed from decoded account fields. */
fun deriveSeedForAccountFields(x16: ByteArray, context384: ByteArray, mid60: ByteArray, sinf2: ByteArray): ByteArray {
    val f = validateAccountFields(x16, context384, mid60)
    val meta = parseSinf2Metadata(sinf2)
    return deriveSeed(f.x16, f.context384, f.mid60, meta.first, meta.second)
}

/** DeriveSeedForSinf2 derives the 384-byte seed from an IC-Info.sids snapshot and sinf2 bytes. */
fun deriveSeedForSinf2(sids: ByteArray, androidId: String, mid60: ByteArray, sinf2: ByteArray): ByteArray {
    if (mid60.size != 60) throw ClassicException("classic: mid60 must be 60 bytes, got ${mid60.size}")
    val af = deriveAccountFields(sids, androidId)
    return deriveSeedForAccountFields(af.first, af.second, mid60, sinf2)
}

/** ReadMediaD80File reads and validates a 384-byte seed file. */
fun readMediaD80File(path: String): ByteArray = readMediaD80File(AmFile(path))

fun readMediaD80File(file: AmFile): ByteArray {
    val raw = file.readBytes()
    if (raw.size != 384 && raw.size != 512) {
        throw ClassicException("classic: media d80 seed must be 384 bytes, got ${raw.size}")
    }
    return raw.copyOf(384)
}
