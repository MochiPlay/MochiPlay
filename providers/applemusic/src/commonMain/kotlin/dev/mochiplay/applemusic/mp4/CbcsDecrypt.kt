package dev.mochiplay.applemusic.mp4

import dev.mochiplay.applemusic.internal.crypto.AmCrypto

data class SubSampleEncryption(
    val bytesOfClearData: Int,
    val bytesOfProtectedData: Int,
)

data class SampleEncryption(
    val iv: ByteArray = ByteArray(0),
    val subSamples: List<SubSampleEncryption> = emptyList(),
) {
    override fun equals(other: Any?): Boolean =
        other is SampleEncryption && iv.contentEquals(other.iv) && subSamples == other.subSamples

    override fun hashCode(): Int = 31 * iv.contentHashCode() + subSamples.hashCode()
}

data class InitEncryption(
    val scheme: String = "cbcs",
    val defaultPerSampleIvSize: Int = 0,
    val defaultConstantIv: ByteArray = ByteArray(0),
    val defaultCryptByteBlock: Int = 0,
    val defaultSkipByteBlock: Int = 0,
    val keyId: ByteArray = ByteArray(0),
) {
    override fun equals(other: Any?): Boolean =
        other is InitEncryption &&
            scheme == other.scheme &&
            defaultPerSampleIvSize == other.defaultPerSampleIvSize &&
            defaultConstantIv.contentEquals(other.defaultConstantIv) &&
            defaultCryptByteBlock == other.defaultCryptByteBlock &&
            defaultSkipByteBlock == other.defaultSkipByteBlock &&
            keyId.contentEquals(other.keyId)

    override fun hashCode(): Int {
        var r = scheme.hashCode()
        r = 31 * r + defaultPerSampleIvSize
        r = 31 * r + defaultConstantIv.contentHashCode()
        r = 31 * r + defaultCryptByteBlock
        r = 31 * r + defaultSkipByteBlock
        r = 31 * r + keyId.contentHashCode()
        return r
    }
}

/**
 * Standard ISO/IEC 23001-7 sample decrypter interface.
 * Callers supply their own authorized content key; no key extraction is included.
 */
interface SampleDecrypter {
    fun decryptSample(sample: ByteArray, encryption: SampleEncryption)
}

/**
 * Standard ISO/IEC 23001-7 §10.4.2 CBCS / §10.2 CBC1 decrypter using AES-128-CBC.
 */
class CbcsDecrypter(
    key: ByteArray,
    defaultIv: ByteArray = ByteArray(0),
    private val cryptBlocks: Int = 0,
    private val skipBlocks: Int = 0,
    private val chainSubsamples: Boolean = false,
) : SampleDecrypter {
    private val keyBytes: ByteArray
    private val defaultIvBytes: ByteArray

    init {
        require(key.size == 16 || key.size == 24 || key.size == 32) { "AES key must be 16, 24, or 32 bytes" }
        require(defaultIv.isEmpty() || defaultIv.size == 8 || defaultIv.size == 16) {
            "CBCS default IV must be 0, 8, or 16 bytes, got ${defaultIv.size}"
        }
        keyBytes = key.copyOf()
        defaultIvBytes = defaultIv.copyOf()
    }

    override fun decryptSample(sample: ByteArray, encryption: SampleEncryption) {
        val ivSrc = if (encryption.iv.isNotEmpty()) encryption.iv else defaultIvBytes
        require(ivSrc.size == 8 || ivSrc.size == 16) {
            "CBCS sample IV must be 8 or 16 bytes, got ${ivSrc.size}"
        }
        val fullIv = ByteArray(16)
        ivSrc.copyInto(fullIv)

        if (encryption.subSamples.isEmpty()) {
            decryptRegionInPlace(sample, 0, sample.size, fullIv)
            return
        }
        if (chainSubsamples && (cryptBlocks == 0 || skipBlocks == 0) && encryption.subSamples.size > 1) {
            val positions = ArrayList<IntRange>(encryption.subSamples.size)
            var total = 0
            var cursor = 0
            for (sub in encryption.subSamples) {
                val start = cursor + sub.bytesOfClearData
                val end = start + sub.bytesOfProtectedData
                require(start >= 0 && end >= start && end <= sample.size) {
                    "CBCS subsample exceeds sample length ($end > ${sample.size})"
                }
                positions.add(start until end)
                total += sub.bytesOfProtectedData
                cursor = end
            }
            val packed = ByteArray(total)
            var off = 0
            for (r in positions) {
                val len = r.last - r.first + 1
                if (len > 0) sample.copyInto(packed, off, r.first, r.last + 1)
                off += len
            }
            val aligned = (packed.size / 16) * 16
            if (aligned > 0) {
                val dec = AmCrypto.aesCbcDecrypt(keyBytes, fullIv, packed.copyOfRange(0, aligned), pkcs7Padding = false)
                dec.copyInto(packed, 0)
            }
            off = 0
            for (r in positions) {
                val len = r.last - r.first + 1
                if (len > 0) packed.copyInto(sample, r.first, off, off + len)
                off += len
            }
            return
        }
        var cursor = 0
        for (sub in encryption.subSamples) {
            val start = cursor + sub.bytesOfClearData
            val end = start + sub.bytesOfProtectedData
            require(start >= 0 && end >= start && end <= sample.size) {
                "CBCS subsample exceeds sample length ($end > ${sample.size})"
            }
            if (end > start) {
                decryptRegionInPlace(sample, start, end - start, fullIv)
            }
            cursor = end
        }
    }

    private fun decryptRegionInPlace(buf: ByteArray, offset: Int, length: Int, iv: ByteArray) {
        if (length < 16) return
        if (cryptBlocks <= 0 || skipBlocks <= 0) {
            val aligned = (length / 16) * 16
            if (aligned == 0) return
            val cipher = buf.copyOfRange(offset, offset + aligned)
            val plain = AmCrypto.aesCbcDecrypt(keyBytes, iv, cipher, pkcs7Padding = false)
            plain.copyInto(buf, offset)
            return
        }
        val cryptBytes = cryptBlocks * 16
        val patternBytes = (cryptBlocks + skipBlocks) * 16
        var chainIv = iv.copyOf()
        var idx = 0
        while (idx < length) {
            val cryptEnd = minOf(idx + cryptBytes, length)
            val aligned = ((cryptEnd - idx) / 16) * 16
            if (aligned == 0) break
            val start = offset + idx
            val nextIv = buf.copyOfRange(start + aligned - 16, start + aligned)
            val cipher = buf.copyOfRange(start, start + aligned)
            val plain = AmCrypto.aesCbcDecrypt(keyBytes, chainIv, cipher, pkcs7Padding = false)
            plain.copyInto(buf, start)
            chainIv = nextIv
            idx += patternBytes
        }
    }
}

/**
 * Standard ISO/IEC 23001-7 §10.1 CENC decrypter using AES-128-CTR implemented
 * on top of AES-ECB so it runs identically on Android minSdk 23 and Desktop JVM.
 */
class CencDecrypter(
    key: ByteArray,
    defaultIv: ByteArray = ByteArray(0),
) : SampleDecrypter {
    private val keyBytes: ByteArray
    private val defaultIvBytes: ByteArray

    init {
        require(key.size == 16 || key.size == 24 || key.size == 32) { "AES key must be 16, 24, or 32 bytes" }
        require(defaultIv.isEmpty() || defaultIv.size == 8 || defaultIv.size == 16) {
            "CENC default IV must be 0, 8, or 16 bytes"
        }
        keyBytes = key.copyOf()
        defaultIvBytes = defaultIv.copyOf()
    }

    override fun decryptSample(sample: ByteArray, encryption: SampleEncryption) {
        val ivSrc = if (encryption.iv.isNotEmpty()) encryption.iv else defaultIvBytes
        require(ivSrc.size == 8 || ivSrc.size == 16) { "CENC sample IV must be 8 or 16 bytes" }
        val counter = ByteArray(16)
        ivSrc.copyInto(counter)
        var blockOffset = 0
        var keystream = ByteArray(0)

        fun cryptRange(start: Int, end: Int) {
            for (i in start until end) {
                if (blockOffset == 0 || blockOffset == 16) {
                    keystream = AmCrypto.aesEcbEncrypt(keyBytes, counter)
                    incrementCounter(counter)
                    blockOffset = 0
                }
                sample[i] = (sample[i].toInt() xor keystream[blockOffset].toInt()).toByte()
                blockOffset++
            }
        }

        if (encryption.subSamples.isEmpty()) {
            cryptRange(0, sample.size)
            return
        }
        var cursor = 0
        for (sub in encryption.subSamples) {
            val start = cursor + sub.bytesOfClearData
            val end = start + sub.bytesOfProtectedData
            require(start >= 0 && end >= start && end <= sample.size) {
                "CENC subsample exceeds sample length ($end > ${sample.size})"
            }
            if (end > start) cryptRange(start, end)
            cursor = end
        }
    }

    private fun incrementCounter(counter: ByteArray) {
        for (i in 15 downTo 0) {
            val next = (counter[i].toInt() and 0xFF) + 1
            counter[i] = (next and 0xFF).toByte()
            if (next <= 0xFF) break
        }
    }
}

fun newSampleDecrypter(encryption: InitEncryption, key: ByteArray, contentIv: ByteArray = ByteArray(0)): SampleDecrypter {
    val effectiveIv = if (contentIv.isNotEmpty()) contentIv else encryption.defaultConstantIv
    val overrideConstant = contentIv.isNotEmpty() && encryption.defaultPerSampleIvSize == 0
    val dec = when (encryption.scheme.lowercase()) {
        "", "cbcs" -> CbcsDecrypter(key, effectiveIv, encryption.defaultCryptByteBlock, encryption.defaultSkipByteBlock)
        "cbc1" -> CbcsDecrypter(key, effectiveIv, 0, 0, chainSubsamples = true)
        "cenc" -> CencDecrypter(key, effectiveIv)
        else -> throw IllegalArgumentException("mp4: unsupported encryption scheme '${encryption.scheme}'")
    }
    if (!overrideConstant) return dec
    return object : SampleDecrypter {
        override fun decryptSample(sample: ByteArray, encryption: SampleEncryption) {
            dec.decryptSample(sample, encryption.copy(iv = ByteArray(0)))
        }
    }
}

/** Progressive sample decrypt buffer that tracks cumulative decrypted bytes. */
class ProgressiveDecryptor(
    private val decrypter: SampleDecrypter,
    private val checkPlausibility: ((List<ByteArray>) -> Boolean)? = null,
) {
    private var verified = false
    private val pendingSamples = mutableListOf<ByteArray>()
    var bytesDecrypted: Long = 0L
        private set

    fun decryptSample(sample: ByteArray, encryption: SampleEncryption = SampleEncryption()): ByteArray {
        val copy = sample.copyOf()
        decrypter.decryptSample(copy, encryption)
        if (!verified && checkPlausibility != null) {
            if (copy.size >= MIN_ENCRYPTED_SAMPLE_LEN) {
                pendingSamples.add(copy)
                if (pendingSamples.size >= DEFAULT_PLAUSIBLE_SAMPLE_COUNT) {
                    check(checkPlausibility.invoke(pendingSamples)) { "mp4: decrypted sample plausibility check failed" }
                    pendingSamples.clear()
                    verified = true
                }
            }
        }
        bytesDecrypted += copy.size
        return copy
    }

    fun finish() {
        if (!verified && checkPlausibility != null && pendingSamples.isNotEmpty()) {
            check(checkPlausibility.invoke(pendingSamples)) { "mp4: decrypted sample plausibility check failed" }
            pendingSamples.clear()
            verified = true
        }
    }
}
