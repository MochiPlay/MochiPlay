package dev.mochiplay.applemusic.widevine

import dev.mochiplay.applemusic.internal.crypto.AmCrypto
import dev.mochiplay.applemusic.internal.crypto.AmEncoding
import java.security.PublicKey
import java.security.interfaces.RSAPrivateCrtKey
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.security.KeyFactory
import java.security.spec.RSAPublicKeySpec

/**
 * Caller-supplied Widevine Device (`.wvd` v2). Zero embedded device credentials.
 * Mirrors `widevine/{device,privacy,session}.go`.
 */
class WidevineDevice private constructor(
    val deviceType: Int,
    val securityLevel: Int,
    val flags: Int,
    val systemId: Long,
    val providerId: String,
    val serialNumber: ByteArray,
    val clientId: ByteArray,
    private val clientInfoInternal: Map<String, String>,
    private val privateKey: RSAPrivateKey,
    private val certPublicKey: RSAPublicKey,
    internal val serviceCertificate: WidevineServiceCertificate? = null,
) {
    /** Defensive copy of the NameValue client_info metadata (Go `ClientInfo`). */
    val clientInfo: Map<String, String> get() = LinkedHashMap(clientInfoInternal)

    /** The device's RSA public key (Go `PublicKey`). */
    val publicKey: PublicKey get() = certPublicKey

    /** Strongly-typed RSA public key accessor. */
    val rsaPublicKey: RSAPublicKey get() = certPublicKey

    fun info(name: String): String = clientInfoInternal[name] ?: ""

    /**
     * Returns a copy of this device that encrypts ClientIdentification for every
     * session with [signedServiceCert] (a root-signed SignedDrmCertificate or
     * SERVICE_CERTIFICATE SignedMessage).
     *
     * This legacy one-argument overload cannot pin the expected service provider;
     * prefer [withServiceCertificate] with an explicit trusted provider string.
     * The certificate is still fully verified against the embedded Widevine root.
     */
    fun withServiceCertificate(signedServiceCert: ByteArray): WidevineDevice {
        val provider = peekServiceProvider(signedServiceCert)
            ?: throw IllegalArgumentException("widevine: service certificate: invalid certificate identity")
        return withServiceCertificate(signedServiceCert, provider)
    }

    /**
     * Returns a copy that encrypts ClientIdentification for every session.
     * [expectedProvider] must come from trusted configuration. An invalid or
     * expired certificate never enables fallback to plaintext identity.
     */
    fun withServiceCertificate(signedServiceCert: ByteArray, expectedProvider: String): WidevineDevice =
        withServiceCertificate(signedServiceCert, expectedProvider, rootPublicKey)

    internal fun withServiceCertificate(
        raw: ByteArray,
        expectedProvider: String,
        root: RSAPublicKey,
    ): WidevineDevice {
        val cert = try {
            verifyWidevineServiceCertificate(raw, expectedProvider, root)
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException("widevine: service certificate: ${e.message}")
        }
        return WidevineDevice(
            deviceType = deviceType,
            securityLevel = securityLevel,
            flags = flags,
            systemId = systemId,
            providerId = providerId,
            serialNumber = serialNumber.copyOf(),
            clientId = clientId,
            clientInfoInternal = clientInfoInternal,
            privateKey = privateKey,
            certPublicKey = certPublicKey,
            serviceCertificate = cert,
        )
    }

    /** Streaming license request for a single key ID (last 16 bytes if longer). */
    fun newSessionForKid(kid: ByteArray): WidevineSession {
        require(kid.isNotEmpty()) { "widevine: empty key ID" }
        val k = if (kid.size > 16) kid.copyOfRange(kid.size - 16, kid.size) else kid
        val psshData = ProtoWire.encodeBytesField(2, k)
        return newSession(psshData, LICENSE_STREAMING)
    }

    /** Alias of Go `NewSessionWithType`. */
    fun newSessionWithType(psshData: ByteArray, licenseType: Int): WidevineSession =
        newSession(psshData, licenseType)

    fun newSession(initData: ByteArray, licenseType: Int = 1): WidevineSession {
        require(initData.isNotEmpty()) { "widevine: empty PSSH data" }
        return WidevineSession(this, initData.copyOf(), licenseType)
    }

    fun newSessionFromPssh(pssh: ByteArray, licenseType: Int = 1): WidevineSession =
        WidevineSession(this, parseWidevinePssh(pssh).initData.copyOf(), licenseType)

    internal fun signRsaPssSha1(message: ByteArray): ByteArray = widevinePssSignSha1(privateKey, message, salt = null)

    internal fun decryptRsaOaepSha1(ciphertext: ByteArray): ByteArray = widevineOaepDecryptSha1(privateKey, ciphertext)

    companion object {
        /** Widevine ROOT DrmCertificate RSA public key (pywidevine 1.9.0 root_cert.public_key, PKCS#1). */
        private const val ROOT_PUBLIC_KEY_B64 =
            "MIIBigKCAYEAtP45w2WQA9s8EZcJ6GjN8sNem/LnTSOxENuHZd/c+581oFcDU0z2bTV9pnjbszbSP5xAqZUmcn+4vmbfxSGYeBUWaF0vRg5Dy4qEOav7sDWAIr40I4urU1ty7Eu1SGlTPkdf/Qn9p3YTjw+S1kzfrnaputkiEKmdcUXW1+EZJYWcU5qX64TXzKiIgiBwJiD9fkBQJ+Ilk2+8PnKg+sG9KbRNglzBtMuccn6w6YoXPhlj/P2CSCu3sjO5fexLuokfJ7ibiEiEqhiSDmX1yGwR/2s25HQ0yowzsfm4jrTmEuACmHlSXkUz/xHc68NTunxgGhE9APvSt6ow+k9eSHdbF9x172/SGW3cvn+weI/cgmBMv+QpBl5pjDkTrRQl7Rmy8p8Bgg1WRIjINewfEbMk4FkNN+RHPOpLf5cxHIF8lIpMfWgVhP+lCP0Y5+cr5EcnEhG4I+xYkzysEtKIbUE9xf4c3Ln41FE+B+UDb6cS6BL3tc6mllU/eLRkglDSM1+RAgMBAAE="

        internal val rootPublicKey: RSAPublicKey by lazy {
            widevineParseRsaPublicKey(widevineBase64Decode(ROOT_PUBLIC_KEY_B64))
        }

        fun parseWvdBase64(b64: String): WidevineDevice =
            parseWvd(widevineBase64Decode(b64.trim()))

        /**
         * Parses and validates a binary Widevine Device (.wvd) version 2 blob,
         * including the ClientIdentification -> SignedDrmCertificate -> DrmCertificate
         * protobuf chain and the RSA public/private key binding.
         */
        fun parseWvd(raw: ByteArray): WidevineDevice {
            if (raw.size < 11 || raw[0] != 'W'.code.toByte() || raw[1] != 'V'.code.toByte() ||
                raw[2] != 'D'.code.toByte() || raw[3] != 2.toByte()
            ) {
                throw IllegalArgumentException("widevine: invalid WVD v2 device")
            }
            val secLevel = raw[5].toInt() and 0xFF
            if (secLevel < SECURITY_LEVEL_L1 || secLevel > SECURITY_LEVEL_L3) {
                throw IllegalArgumentException("widevine: unsupported security level $secLevel")
            }
            var at = 7
            val keyLen = ((raw[at].toInt() and 0xFF) shl 8) or (raw[at + 1].toInt() and 0xFF)
            at += 2
            if (keyLen == 0 || at + keyLen + 2 > raw.size) {
                throw IllegalArgumentException("widevine: invalid WVD v2 device")
            }
            val keyDer = raw.copyOfRange(at, at + keyLen)
            val privateKey = try {
                widevineParseRsaPrivateKey(keyDer)
            } catch (e: Exception) {
                throw IllegalArgumentException("widevine: parse device private key: ${e.message}")
            }
            at += keyLen
            val idLen = ((raw[at].toInt() and 0xFF) shl 8) or (raw[at + 1].toInt() and 0xFF)
            at += 2
            if (idLen == 0 || at + idLen != raw.size) {
                throw IllegalArgumentException("widevine: invalid WVD v2 device")
            }
            val clientIdRaw = raw.copyOfRange(at, at + idLen)

            val privPub = (privateKey as? RSAPrivateCrtKey)?.let { crt ->
                KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(crt.modulus, crt.publicExponent)) as RSAPublicKey
            } ?: throw IllegalArgumentException("widevine: device private key has no public exponent")

            val meta = parseAndVerifyClientId(clientIdRaw, privPub)
            return WidevineDevice(
                deviceType = raw[4].toInt() and 0xFF,
                securityLevel = secLevel,
                flags = raw[6].toInt() and 0xFF,
                systemId = meta.systemId,
                providerId = meta.providerId,
                serialNumber = meta.serialNumber,
                clientId = clientIdRaw,
                clientInfoInternal = meta.clientInfo,
                privateKey = privateKey,
                certPublicKey = privPub,
            )
        }

        private class ClientIdMetadata(
            val systemId: Long,
            val providerId: String,
            val serialNumber: ByteArray,
            val clientInfo: Map<String, String>,
        )

        private fun parseAndVerifyClientId(clientIdRaw: ByteArray, privPub: RSAPublicKey): ClientIdMetadata {
            val cid = try {
                decodeWidevineFields(clientIdRaw)
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException("widevine: parse ClientIdentification: ${e.message}")
            }
            val token = cid.bytesOf(2)?.takeIf { it.isNotEmpty() }
                ?: throw IllegalArgumentException("widevine: ClientIdentification missing token")
            val signedCert = try {
                decodeWidevineFields(token)
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException("widevine: parse SignedDrmCertificate: ${e.message}")
            }
            val drmCertRaw = signedCert.bytesOf(1)?.takeIf { it.isNotEmpty() }
                ?: throw IllegalArgumentException("widevine: SignedDrmCertificate missing drm_certificate")
            val drmCert = try {
                decodeWidevineFields(drmCertRaw)
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException("widevine: parse DrmCertificate: ${e.message}")
            }
            val pubDer = drmCert.bytesOf(4)?.takeIf { it.isNotEmpty() }
                ?: throw IllegalArgumentException("widevine: DrmCertificate missing public_key")
            val certPub = try {
                widevineParseRsaPublicKey(pubDer)
            } catch (e: Exception) {
                throw IllegalArgumentException("widevine: parse DrmCertificate public_key: ${e.message}")
            }
            if (!widevineRsaPublicKeysEqual(certPub, privPub)) {
                throw IllegalArgumentException("widevine: DrmCertificate public key does not match private key")
            }
            val sysId = drmCert.numberOf(5) ?: 0L
            val providerRaw = drmCert.bytesOf(7) ?: ByteArray(0)
            val serialRaw = drmCert.bytesOf(2) ?: ByteArray(0)

            val info = LinkedHashMap<String, String>()
            for (entry in cid.allBytesOf(3)) {
                val nv = try {
                    decodeWidevineFields(entry)
                } catch (e: IllegalArgumentException) {
                    throw IllegalArgumentException("widevine: parse client_info entry: ${e.message}")
                }
                val name = nv.bytesOf(1)
                val value = nv.bytesOf(2) ?: ByteArray(0)
                if (name != null && name.isNotEmpty()) {
                    info[name.decodeToString()] = value.decodeToString()
                }
            }
            return ClientIdMetadata(
                systemId = sysId and 0xFFFF_FFFFL,
                providerId = providerRaw.decodeToString(),
                serialNumber = serialRaw.copyOf(),
                clientInfo = info,
            )
        }
    }
}

/** A verified Widevine service certificate (root-signed RSA certificate). */
internal class WidevineServiceCertificate(
    val provider: String,
    val serialNumber: ByteArray,
    val key: RSAPublicKey,
    var expires: Long,
) {
    /** Encrypts ClientIdentification as the `ClientIdentification.protected` message. */
    fun encrypt(clientId: ByteArray, nowSeconds: Long): ByteArray {
        if (expires != 0L && nowSeconds >= expires) {
            throw IllegalArgumentException("expired service certificate")
        }
        val keyBytes = AmCrypto.secureRandomBytes(16)
        val iv = AmCrypto.secureRandomBytes(16)
        val pad = 16 - clientId.size % 16
        val padded = clientId.copyOf(clientId.size + pad)
        for (i in clientId.size until padded.size) padded[i] = pad.toByte()
        val encrypted = AmCrypto.aesCbcEncrypt(keyBytes, iv, padded, pkcs7Padding = false)
        val wrapped = widevineOaepEncryptSha1(this.key, keyBytes)
        return ProtoWire.encodeMessage(
            ProtoWire.encodeBytesField(1, provider.encodeToByteArray()),
            ProtoWire.encodeBytesField(2, serialNumber),
            ProtoWire.encodeBytesField(3, encrypted),
            ProtoWire.encodeBytesField(4, iv),
            ProtoWire.encodeBytesField(5, wrapped),
        )
    }
}

private fun widevineUnsignedGt(a: Long, b: Long): Boolean = (a xor Long.MIN_VALUE) > (b xor Long.MIN_VALUE)

private fun widevineStrictUtf8(bytes: ByteArray): String? = try {
    bytes.decodeToString(throwOnInvalidSequence = true)
} catch (_: CharacterCodingException) {
    null
}

/** Unwraps a SERVICE_CERTIFICATE SignedMessage wrapper when field 1 carries a message type. */
private fun unwrapServiceSignedMessage(raw: ByteArray): ProtoFields {
    var signed = decodeWidevineFields(raw)
    val typ = signed.numberOf(1)
    if (typ != null) {
        val body = signed.bytesOf(2)
        if (typ != 5L || body == null || signed[1].size != 1 || signed[2].size != 1) {
            throw IllegalArgumentException("invalid SignedMessage")
        }
        signed = decodeWidevineFields(body)
    }
    return signed
}

private fun peekServiceProvider(raw: ByteArray): String? = try {
    val signed = unwrapServiceSignedMessage(raw)
    val data = signed.bytesOf(1)
    if (data == null || data.isEmpty()) null else {
        val cert = decodeWidevineFields(data)
        val id = cert.bytesOf(7)
        if (id == null || id.isEmpty()) null else widevineStrictUtf8(id)
    }
} catch (_: Exception) {
    null
}

/**
 * Full port of `widevine.verifyServiceCertificate`. Verifies the root RSA-PSS-SHA1
 * signature, provider pinning, certificate type, service usages (including packed
 * and scalar records), validity window, single RSA key algorithm and key strength.
 */
internal fun verifyWidevineServiceCertificate(
    raw: ByteArray,
    provider: String,
    root: RSAPublicKey,
): WidevineServiceCertificate {
    if (raw.size > (64 shl 10)) throw IllegalArgumentException("message too large")
    val signed = unwrapServiceSignedMessage(raw)
    val data = signed.bytesOf(1) ?: ByteArray(0)
    val signature = signed.bytesOf(2) ?: ByteArray(0)
    val hash = signed.numberOf(4)
    val hasHash = hash != null
    if (signed[1].size != 1 || signed[2].size != 1 || data.isEmpty() || signed[3].isNotEmpty() ||
        (signed[4].isNotEmpty() && (!hasHash || signed[4].size != 1 || (hash != 0L && hash != 1L)))
    ) {
        throw IllegalArgumentException("expected direct RSA-PSS-SHA1 root signature")
    }
    if (!widevinePssVerifySha1(root, data, signature, 20)) {
        throw IllegalArgumentException("signature: invalid root signature")
    }
    val cert = decodeWidevineFields(data)
    for (n in intArrayOf(1, 2, 3, 4, 7, 9, 12)) {
        if (cert[n].size > 1) throw IllegalArgumentException("duplicate certificate field $n")
    }
    val typ = cert.numberOf(1) ?: 0L
    val serial = cert.bytesOf(2) ?: ByteArray(0)
    val id = cert.bytesOf(7) ?: ByteArray(0)
    val idStr = widevineStrictUtf8(id)
    if (typ != 3L || serial.size != 16 || provider.isEmpty() || idStr == null || idStr != provider) {
        throw IllegalArgumentException("invalid service identity or provider mismatch")
    }
    val alg = cert.numberOf(9)
    if ((cert[9].isNotEmpty() && alg != 1L) || cert[11].isNotEmpty()) {
        throw IllegalArgumentException("expected single RSA key")
    }
    if (cert[8].isNotEmpty()) {
        var allowed = false
        for (usage in cert[8]) {
            if (usage.fixed) throw IllegalArgumentException("invalid wire type for service types")
            if (usage.isNum) {
                if (usage.num == 1L || usage.num == 2L) allowed = true
                continue
            }
            val packed = usage.bytes ?: continue
            var p = 0
            while (p < packed.size) {
                val u = readUvarint(packed, p) ?: throw IllegalArgumentException("invalid packed service types")
                if (u.value == 1L || u.value == 2L) allowed = true
                p = u.next
            }
        }
        if (!allowed) throw IllegalArgumentException("certificate does not allow license service")
    }
    val now = System.currentTimeMillis() / 1000L
    val created = cert.numberOf(3)
    val expires = cert.numberOf(12)
    if (created == null || widevineUnsignedGt(created, now) ||
        (cert[12].isNotEmpty() && expires == null) ||
        (expires != null && widevineUnsignedGt(expires, 0xFFFF_FFFFL)) ||
        (expires != null && expires != 0L && !widevineUnsignedGt(expires, now))
    ) {
        throw IllegalArgumentException("invalid validity period")
    }
    val der = cert.bytesOf(4) ?: ByteArray(0)
    val key = try {
        widevineParseRsaPublicKey(der)
    } catch (_: Exception) {
        throw IllegalArgumentException("invalid RSA encryption key")
    }
    val bits = key.modulus.bitLength()
    if (bits < 2048 || bits > 8192) throw IllegalArgumentException("invalid RSA encryption key")
    return WidevineServiceCertificate(provider, serial.copyOf(), key, expires ?: 0L)
}

/**
 * Widevine license session mirroring `widevine.Session`: holds the signed
 * license request and verifies/decrypts the LICENSE response that answers it.
 */
class WidevineSession internal constructor(
    private val device: WidevineDevice,
    private val initData: ByteArray,
    private val licenseType: Int,
) {
    /** Serialized SignedMessage (LICENSE_REQUEST) to send to the license server. */
    val challengeBytes: ByteArray

    /** Raw LicenseRequest protobuf signed by the device (also the CMAC/HMAC context). */
    val requestBytes: ByteArray

    /** Random 16-byte request id embedded as uppercase hex in WidevinePsshData. */
    val requestId: ByteArray

    init {
        require(initData.isNotEmpty()) { "widevine: empty PSSH data" }
        val effectiveType = if (licenseType <= 0) LICENSE_STREAMING else licenseType
        val nowMs = System.currentTimeMillis()
        val now = nowMs / 1000L
        val rid = ByteArray(16)
        AmCrypto.secureRandomBytes(4).copyInto(rid, 0)
        var ms = nowMs.toULong()
        for (i in 0 until 8) {
            rid[8 + i] = (ms and 0xFFuL).toByte()
            ms = ms shr 8
        }
        requestId = rid
        val ridHex = AmEncoding.toHex(rid).uppercase()

        // ContentIdentification.WidevinePsshData: pssh_data, license_type, request_id.
        val widevinePssh = ProtoWire.encodeMessage(
            ProtoWire.encodeBytesField(1, initData),
            ProtoWire.encodeVarintField(2, effectiveType.toLong()),
            ProtoWire.encodeBytesField(3, ridHex.encodeToByteArray()),
        )
        val contentId = ProtoWire.encodeBytesField(1, widevinePssh)
        var nonce = 0L
        while (nonce == 0xFFFF_FFFFL) {
            nonce = AmCrypto.secureRandomBytes(4).fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 0xFF) }
        }
        var request = if (device.serviceCertificate == null) {
            ProtoWire.encodeBytesField(1, device.clientId)
        } else {
            ByteArray(0)
        }
        request = ProtoWire.encodeMessage(
            request,
            ProtoWire.encodeBytesField(2, contentId),
            ProtoWire.encodeVarintField(3, 1L), // NEW
            ProtoWire.encodeVarintField(4, now),
            ProtoWire.encodeVarintField(6, 21L), // VERSION_2_1
            ProtoWire.encodeVarintField(7, nonce),
        )
        val service = device.serviceCertificate
        if (service != null) {
            val encrypted = try {
                service.encrypt(device.clientId, now)
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException("widevine: protect client identity: ${e.message}")
            }
            request = ProtoWire.encodeMessage(request, ProtoWire.encodeBytesField(8, encrypted))
        }
        requestBytes = request
        val signature = device.signRsaPssSha1(request)
        challengeBytes = ProtoWire.encodeMessage(
            ProtoWire.encodeVarintField(1, 1L), // LICENSE_REQUEST
            ProtoWire.encodeBytesField(2, request),
            ProtoWire.encodeBytesField(3, signature),
        )
    }

    /** Returns the serialized LICENSE_REQUEST SignedMessage. */
    fun challenge(): ByteArray = challengeBytes

    /**
     * Verifies the SignedMessage (LICENSE) response: RSA-OAEP-SHA1 session key,
     * HMAC-SHA256 body signature keyed by the request-bound auth key, then
     * AES-CMAC key derivation and AES-128-CBC content key unwrapping.
     */
    fun keys(license: ByteArray): List<WidevineContentKey> {
        val msg = decodeWidevineFields(license)
        if (msg.numberOf(1) != 2L) throw IllegalArgumentException("widevine: message is not a license")
        val body = msg.bytesOf(2) ?: throw IllegalArgumentException("widevine: license is missing body or session key")
        val signature = msg.bytesOf(3)
        val sessionKeyCipher = msg.bytesOf(4) ?: throw IllegalArgumentException("widevine: license is missing body or session key")
        if (signature == null || signature.isEmpty()) throw IllegalArgumentException("widevine: license is missing signature")

        val sessionKey = try {
            device.decryptRsaOaepSha1(sessionKeyCipher)
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException("widevine: decrypt session key: ${e.message}")
        }
        if (sessionKey.size != 16) throw IllegalArgumentException("widevine: unexpected session key length ${sessionKey.size}")

        val authKey = deriveWidevineAuthKey(sessionKey, requestBytes)
        val mac = AmCrypto.hmacSha256(authKey, body)
        if (!AmCrypto.constantTimeEquals(signature, mac)) {
            throw IllegalArgumentException("widevine: invalid license signature")
        }

        val encryptionKey = deriveWidevineEncKey(sessionKey, requestBytes)
        val container = decodeWidevineFields(body)
        val out = ArrayList<WidevineContentKey>()
        for (raw in container.allBytesOf(3)) {
            val k = decodeWidevineFields(raw)
            val kid = k.bytesOf(1) ?: ByteArray(0)
            val type = (k.numberOf(4) ?: 0L).toInt()
            val iv = k.bytesOf(2)
            val encrypted = k.bytesOf(3)
            val key = if (iv != null && encrypted != null) widevineAesCbcDecrypt(encryptionKey, iv, encrypted) else ByteArray(0)
            out.add(WidevineContentKey(kid = kid, key = key, type = type, iv = iv ?: ByteArray(0)))
        }
        return out
    }

    /** Only keys of type KEY_TYPE_CONTENT with a decrypted key; error when none. */
    fun contentKeys(license: ByteArray): List<WidevineContentKey> {
        val all = keys(license)
        val out = all.filter { it.type == KEY_TYPE_CONTENT && it.key.isNotEmpty() }
        if (out.isEmpty()) throw IllegalArgumentException("widevine: license contains no content keys")
        return out
    }

    /**
     * Legacy facade: verifies the license response and returns every unwrapped
     * key container (the behavior of Go `Session.Keys`). Use [contentKeys] to
     * filter to KEY_TYPE_CONTENT.
     */
    fun parseLicense(response: ByteArray): List<WidevineContentKey> = keys(response)
}
