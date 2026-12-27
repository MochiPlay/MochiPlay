package dev.mochiplay.applemusic.playready

import dev.mochiplay.applemusic.internal.crypto.AmCrypto
import dev.mochiplay.applemusic.internal.crypto.AmEncoding
import dev.mochiplay.applemusic.internal.platform.amBigIntFromHex
import dev.mochiplay.applemusic.internal.platform.amCurrentTimeMillis

/**
 * Caller-supplied PlayReady Device (`.prd` v2/v3). Zero embedded device credentials.
 * Mirrors `playready/{device,bcert,trust,response,session,xmr}.go`.
 */
class PlayReadyDevice private constructor(
    val version: Int,
    val securityLevel: Int,
    val manufacturer: String,
    val modelName: String,
    val modelNumber: String,
    val certChain: BCertChain,
    private val rawCertChain: ByteArray,
    private val groupKey: P256PrivateKey?,
    private val encryptionKey: P256PrivateKey,
    private val signingKey: P256PrivateKey,
) {
    /** Raw BCERT certificate chain bytes. */
    val groupCertificateChain: ByteArray get() = rawCertChain.copyOf()

    internal val rawCertChainBytes: ByteArray get() = rawCertChain

    /** The device's ECC-P256 encryption public key. */
    fun encryptionPublicKey(): P256PublicKey = encryptionKey.public

    /** The device's ECC-P256 signing public key. */
    fun signingPublicKey(): P256PublicKey = signingKey.public

    internal fun encryptionPrivateKey(): P256PrivateKey = encryptionKey

    internal fun signingPrivateKey(): P256PrivateKey = signingKey

    /** ECDSA-P256-SHA256 over [data], returned as the raw 64-byte `r || s` signature. */
    fun signEcdsaP256Sha256(data: ByteArray): ByteArray = signEcdsaRaw(signingKey, data)

    /**
     * Authenticates the original device BCERT chain against the Microsoft
     * PlayReady root issuer and checks that the leaf is a device certificate
     * whose signing and encryption key usages bind both private keys.
     */
    fun verifyCertificateChain() {
        val chain = verifyBCertChain(rawCertChain)
        val leaf = chain.leaf() ?: throw IllegalArgumentException("playready: expected device certificate")
        if (leaf.certType != CERT_TYPE_DEVICE) throw IllegalArgumentException("playready: expected device certificate")
        var sign = false
        var encrypt = false
        for (key in leaf.keys) {
            val pub = key.publicKey ?: continue
            sign = sign || (key.hasUsage(KEY_USAGE_SIGN) && pub == signingKey.public)
            encrypt = encrypt or (key.hasUsage(KEY_USAGE_ENCRYPT_KEY) && pub == encryptionKey.public)
        }
        if (!sign || !encrypt) throw IllegalArgumentException("playready: device key binding incomplete")
    }

    fun newSession(wrmHeader: WrmHeader): PlayReadySession = PlayReadySession(this, wrmHeader)

    /** Parses initData (PSSH box, PlayReady Object, or WRMHEADER XML) and starts a session. */
    fun newSessionFromInitData(initData: ByteArray): PlayReadySession = PlayReadySession(this, parseWrmHeader(initData))

    companion object {
        fun parsePrdBase64(b64: String): PlayReadyDevice = parsePrd(prBase64Decode(b64.trim()))

        /**
         * Parses and validates a binary PlayReady Device (.prd) v2 or v3 blob:
         * ECC-P256 private scalar slots, BCERT chain structure, security level
         * SL150/SL2000/SL3000 and the leaf certificate key bindings.
         * Call [verifyCertificateChain] to authenticate the chain before use.
         */
        fun parsePrd(raw: ByteArray): PlayReadyDevice {
            if (raw.size < 8 || raw[0] != 'P'.code.toByte() || raw[1] != 'R'.code.toByte() || raw[2] != 'D'.code.toByte()) {
                throw IllegalArgumentException("playready: invalid PRD header")
            }
            val version = raw[3].toInt() and 0xFF
            var groupKey: P256PrivateKey? = null
            var encryptionKey: P256PrivateKey? = null
            var signingKey: P256PrivateKey? = null
            val certRaw: ByteArray
            when (version) {
                2 -> {
                    val certLen = readU32BE(raw, 4)
                    if (certLen <= 0 || 8 + certLen + 2L * PRD_SCALAR_SIZE != raw.size.toLong()) {
                        throw IllegalArgumentException("playready: invalid PRD v2 length")
                    }
                    certRaw = raw.copyOfRange(8, 8 + certLen.toInt())
                    var at = 8 + certLen.toInt()
                    encryptionKey = try {
                        parseEccScalar96(raw.copyOfRange(at, at + PRD_SCALAR_SIZE))
                    } catch (e: IllegalArgumentException) {
                        throw IllegalArgumentException("playready: parse v2 encryption_key: ${e.message}")
                    }
                    at += PRD_SCALAR_SIZE
                    signingKey = try {
                        parseEccScalar96(raw.copyOfRange(at, at + PRD_SCALAR_SIZE))
                    } catch (e: IllegalArgumentException) {
                        throw IllegalArgumentException("playready: parse v2 signing_key: ${e.message}")
                    }
                }
                3 -> {
                    val hdr = 4 + 3 * PRD_SCALAR_SIZE + 4
                    if (raw.size < hdr) throw IllegalArgumentException("playready: truncated PRD v3 device")
                    var at = 4
                    groupKey = try {
                        parseEccScalar96(raw.copyOfRange(at, at + PRD_SCALAR_SIZE))
                    } catch (e: IllegalArgumentException) {
                        throw IllegalArgumentException("playready: parse v3 group_key: ${e.message}")
                    }
                    at += PRD_SCALAR_SIZE
                    encryptionKey = try {
                        parseEccScalar96(raw.copyOfRange(at, at + PRD_SCALAR_SIZE))
                    } catch (e: IllegalArgumentException) {
                        throw IllegalArgumentException("playready: parse v3 encryption_key: ${e.message}")
                    }
                    at += PRD_SCALAR_SIZE
                    signingKey = try {
                        parseEccScalar96(raw.copyOfRange(at, at + PRD_SCALAR_SIZE))
                    } catch (e: IllegalArgumentException) {
                        throw IllegalArgumentException("playready: parse v3 signing_key: ${e.message}")
                    }
                    at += PRD_SCALAR_SIZE
                    val certLen = readU32BE(raw, at)
                    at += 4
                    if (certLen <= 0 || at + certLen != raw.size.toLong()) {
                        throw IllegalArgumentException("playready: invalid PRD v3 certificate length")
                    }
                    certRaw = raw.copyOfRange(at, at + certLen.toInt())
                }
                else -> throw IllegalArgumentException("playready: unsupported PRD version $version")
            }

            val chain = parseBCertChain(certRaw)
            val leaf = chain.leaf() ?: throw IllegalArgumentException("playready: empty BCERT chain")
            when (leaf.securityLevel) {
                SECURITY_LEVEL_150, SECURITY_LEVEL_2000, SECURITY_LEVEL_3000 -> Unit
                else -> throw IllegalArgumentException("playready: unsupported security level SL${leaf.securityLevel}")
            }
            verifyLeafCertKeys(leaf, groupKey, encryptionKey!!, signingKey!!)

            return PlayReadyDevice(
                version = version,
                securityLevel = leaf.securityLevel,
                manufacturer = leaf.manufacturer.manufacturer,
                modelName = leaf.manufacturer.modelName,
                modelNumber = leaf.manufacturer.modelNumber,
                certChain = chain,
                rawCertChain = certRaw.copyOf(),
                groupKey = groupKey,
                encryptionKey = encryptionKey,
                signingKey = signingKey,
            )
        }
    }
}

private fun verifyLeafCertKeys(
    leaf: BCert,
    groupKey: P256PrivateKey?,
    encryptionKey: P256PrivateKey,
    signingKey: P256PrivateKey,
) {
    if (leaf.keys.isEmpty()) throw IllegalArgumentException("playready: leaf BCERT contains no public keys")
    var matched = 0
    for (k in leaf.keys) {
        val pub = k.publicKey ?: continue
        if (k.hasUsage(KEY_USAGE_ENCRYPT_KEY)) {
            if (pub != encryptionKey.public) {
                throw IllegalArgumentException("playready: leaf BCERT encryption public key does not match device encryption_key")
            }
            matched++
            continue
        }
        if (k.hasUsage(KEY_USAGE_SIGN)) {
            if (pub == signingKey.public) {
                matched++
                continue
            }
            // Group/issuer leaf certs in PRD v3 may bind their signing key to group_key.
            if (groupKey != null && pub == groupKey.public) {
                matched++
                continue
            }
            throw IllegalArgumentException("playready: leaf BCERT signing public key does not match device signing_key")
        }
        if (groupKey != null && pub == groupKey.public) matched++
    }
    if (matched == 0) throw IllegalArgumentException("playready: no device private key matches leaf BCERT public keys")
}

private val wmrmServerPublicKey: P256PublicKey by lazy {
    P256PublicKey(
        amBigIntFromHex("c8b6af16ee941aadaa5389b4af2c10e356be42af175ef3face93254e7b0b3d9b"),
        amBigIntFromHex("982b27b5cb2341326e56aa857dbfd5c634ce2cf9ea74fca8f2af5957efeea562"),
    )
}

private fun playReadyProtocolVersion(headerVersion: String): Int = when (headerVersion.trim()) {
    "4.3.0.0" -> 5
    "4.2.0.0" -> 4
    else -> 1
}

private fun buildClientDataXml(certChain: ByteArray): String =
    "<Data><CertificateChains><CertificateChain> ${AmEncoding.base64Encode(certChain)} </CertificateChain></CertificateChains>" +
        "<Features><Feature Name=\"AESCBC\"></Feature><REE><AESCBCS></AESCBCS></REE></Features></Data>"

private fun sha256(data: ByteArray): ByteArray = AmCrypto.sha256(data)

/**
 * Holds a signed PlayReady SOAP AcquireLicense challenge and the device state
 * required to verify the SOAP response and decrypt the XMR licenses it carries.
 */
class PlayReadySession internal constructor(
    private val device: PlayReadyDevice,
    val header: WrmHeader,
) {
    /** UTF-8 SOAP AcquireLicense XML document to POST to [laUrl]. */
    val challenge: ByteArray
    val laUrl: String
    private val sessionNonce: ByteArray

    /** 16-byte random license nonce embedded in the challenge (returns a defensive copy). */
    val nonce: ByteArray get() = sessionNonce.copyOf()

    internal val xmlKey: ByteArray
    internal val xmlIV: ByteArray
    internal val xmlPub: ByteArray

    init {
        if (header.rawXml.trim().isEmpty()) throw IllegalArgumentException("playready: empty WRMHEADER")
        laUrl = header.laUrl
        sessionNonce = AmCrypto.secureRandomBytes(16)
        val nonceB64 = AmEncoding.base64Encode(sessionNonce)

        // Per-session XML encryption key: a fresh P-256 key pair whose public X
        // coordinate supplies the AES-128 IV (first 16 bytes) and key (last 16).
        val sessionKey = generateP256Key()
        val pubPoint = sessionKey.public.encode()
        val xBytes = pubPoint.copyOfRange(0, 32)
        xmlIV = xBytes.copyOfRange(0, 16)
        xmlKey = xBytes.copyOfRange(16, 32)
        xmlPub = pubPoint.copyOfRange(0, 64)

        val clientDataXml = buildClientDataXml(device.rawCertChainBytes)
        val encryptedClient = prAesCbcEncryptPkcs7(xmlKey, xmlIV, clientDataXml.encodeToByteArray())
        val clientData = xmlIV + encryptedClient

        val wrmserverData = elgamalEncryptPoint(wmrmServerPublicKey, sessionKey.public)
        val protocolVersion = playReadyProtocolVersion(header.version)
        val now = amCurrentTimeMillis() / 1000L

        val laElem = "<LA xmlns=\"$NS_PROTOCOLS\" Id=\"SignedData\" xml:space=\"preserve\">" +
            "<Version>$protocolVersion</Version>" +
            "<ContentHeader>${header.rawXml}</ContentHeader>" +
            "<CLIENTINFO><CLIENTVERSION>$DEFAULT_CLIENT_VERSION</CLIENTVERSION></CLIENTINFO>" +
            "<LicenseNonce>$nonceB64</LicenseNonce>" +
            "<ClientTime>$now</ClientTime>" +
            "<EncryptedData xmlns=\"$NS_XMLENC\" Type=\"${NS_XMLENC}Element\">" +
            "<EncryptionMethod Algorithm=\"${NS_XMLENC}aes128-cbc\"></EncryptionMethod>" +
            "<KeyInfo xmlns=\"$NS_XMLDSIG\">" +
            "<EncryptedKey xmlns=\"$NS_XMLENC\">" +
            "<EncryptionMethod Algorithm=\"${NS_PROTOCOLS}#ecc256\"></EncryptionMethod>" +
            "<KeyInfo xmlns=\"$NS_XMLDSIG\"><KeyName>WMRMServer</KeyName></KeyInfo>" +
            "<CipherData><CipherValue>${AmEncoding.base64Encode(wrmserverData)}</CipherValue></CipherData>" +
            "</EncryptedKey>" +
            "</KeyInfo>" +
            "<CipherData><CipherValue>${AmEncoding.base64Encode(clientData)}</CipherValue></CipherData>" +
            "</EncryptedData>" +
            "</LA>"

        val laDigestB64 = AmEncoding.base64Encode(sha256(laElem.encodeToByteArray()))

        val signedInfo = "<SignedInfo xmlns=\"$NS_XMLDSIG\">" +
            "<CanonicalizationMethod Algorithm=\"$C14N_URI\"></CanonicalizationMethod>" +
            "<SignatureMethod Algorithm=\"${NS_PROTOCOLS}#ecdsa-sha256\"></SignatureMethod>" +
            "<Reference URI=\"#SignedData\">" +
            "<DigestMethod Algorithm=\"${NS_PROTOCOLS}#sha256\"></DigestMethod>" +
            "<DigestValue>$laDigestB64</DigestValue>" +
            "</Reference>" +
            "</SignedInfo>"

        val sigRaw = signEcdsaRaw(device.signingPrivateKey(), signedInfo.encodeToByteArray())
        val sigB64 = AmEncoding.base64Encode(sigRaw)
        val signPubB64 = AmEncoding.base64Encode(device.signingPublicKey().encode())

        challenge = (
            "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
                "<soap:Envelope xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" " +
                "xmlns:xsd=\"http://www.w3.org/2001/XMLSchema\" xmlns:soap=\"$NS_SOAP\">" +
                "<soap:Body>" +
                "<AcquireLicense xmlns=\"$NS_PROTOCOLS\"><challenge><Challenge xmlns=\"$NS_MESSAGES\">" +
                laElem +
                "<Signature xmlns=\"$NS_XMLDSIG\">$signedInfo<SignatureValue>$sigB64</SignatureValue>" +
                "<KeyInfo xmlns=\"$NS_XMLDSIG\"><KeyValue><ECCKeyValue><PublicKey>$signPubB64</PublicKey>" +
                "</ECCKeyValue></KeyValue></KeyInfo></Signature>" +
                "</Challenge></challenge></AcquireLicense>" +
                "</soap:Body></soap:Envelope>"
            ).encodeToByteArray()
    }

    /** UTF-8 SOAP AcquireLicense XML text (legacy facade). */
    fun challengeXml(): String = challenge.decodeToString()

    /**
     * Parses a PlayReady license response (raw XMR, unsigned SOAP containing
     * base64 `<License>` elements, or a signed SOAP response) and decrypts all
     * content keys. Unsigned transports remain accepted here for compatibility;
     * use [verifiedKeys] to require a signed SOAP response bound to this session.
     */
    fun keys(response: ByteArray): List<PlayReadyKey> = keys(response, false, playReadyRootIssuer)

    /** Requires a signed SOAP response bound to this session; rejects unsigned SOAP and raw XMR. */
    fun verifiedKeys(response: ByteArray): List<PlayReadyKey> = keys(response, true, playReadyRootIssuer)

    internal fun keys(response: ByteArray, strict: Boolean, root: P256PublicKey): List<PlayReadyKey> {
        if (!strict) {
            val raw = trimLeftAsciiSpace(response)
            if (raw.size >= 4 && raw[0] == 'X'.code.toByte() && raw[1] == 'M'.code.toByte() &&
                raw[2] == 'R'.code.toByte() && raw[3] == 0.toByte()
            ) {
                return parseXMR(raw, device.encryptionPrivateKey(), allowPadding = true)
            }
        }
        if (response.size > (8 shl 20)) throw IllegalArgumentException("playready: oversized SOAP response")
        val trimmed = trimAsciiSpace(response)
        var xmrBlobs: List<ByteArray>? = null
        if (!strict) xmrBlobs = extractLicensesFromSOAP(trimmed)
        if (xmrBlobs == null) xmrBlobs = verifyResponse(trimmed, sessionNonce, root)
        val all = ArrayList<PlayReadyKey>()
        for (blob in xmrBlobs) all.addAll(parseXMR(blob, device.encryptionPrivateKey()))
        if (all.isEmpty()) throw IllegalArgumentException("playready: license response contains no keys")
        return all
    }

    /**
     * Legacy facade: extracts base64 `<License>` XMR payloads from an unsigned
     * SOAP response. Signed responses are rejected here because they must be
     * authenticated through [keys] or [verifiedKeys].
     */
    fun extractXmrLicenses(soapXml: String): List<ByteArray> {
        return extractLicensesFromSOAP(soapXml.trim().encodeToByteArray())
            ?: throw IllegalArgumentException("playready: SOAP response is signed; use keys()/verifiedKeys()")
    }
}

/** Result of [verifyChallenge]. */
class VerifiedChallenge(
    val header: WrmHeader,
    val certChain: BCertChain?,
    val signingPublicKey: P256PublicKey,
    val nonce: ByteArray,
)

private fun isAsciiSpace(b: Int): Boolean = b == 0x20 || b == 0x09 || b == 0x0A || b == 0x0D || b == 0x0B || b == 0x0C

private fun trimLeftAsciiSpace(data: ByteArray): ByteArray {
    var start = 0
    while (start < data.size && isAsciiSpace(data[start].toInt() and 0xFF)) start++
    return if (start == 0) data else data.copyOfRange(start, data.size)
}

private fun trimAsciiSpace(data: ByteArray): ByteArray {
    var start = 0
    var end = data.size
    while (start < end && isAsciiSpace(data[start].toInt() and 0xFF)) start++
    while (end > start && isAsciiSpace(data[end - 1].toInt() and 0xFF)) end--
    return if (start == 0 && end == data.size) data else data.copyOfRange(start, end)
}

private fun indexOfBytes(data: ByteArray, pattern: ByteArray, from: Int = 0): Int {
    if (pattern.isEmpty()) return from
    var i = from
    outer@ while (i + pattern.size <= data.size) {
        for (j in pattern.indices) if (data[i + j] != pattern[j]) {
            i++
            continue@outer
        }
        return i
    }
    return -1
}

internal fun extractElementSlice(doc: ByteArray, openPrefix: String, closeTag: String): ByteArray {
    val open = openPrefix.encodeToByteArray()
    val close = closeTag.encodeToByteArray()
    val start = indexOfBytes(doc, open)
    if (start < 0) throw IllegalArgumentException("missing $openPrefix")
    val end = indexOfBytes(doc, close, start)
    if (end < 0) throw IllegalArgumentException("missing $closeTag")
    return doc.copyOfRange(start, end + close.size)
}

/**
 * Validates the XMLDSig SHA-256 digest and ECDSA-P256-SHA256 signature of a
 * PlayReady SOAP AcquireLicense challenge and returns the embedded WRMHEADER,
 * BCERT chain (parsed, unverified) and signing public key.
 */
fun verifyChallenge(challengeXml: ByteArray): VerifiedChallenge {
    val laSlice = try {
        extractElementSlice(challengeXml, "<LA ", "</LA>")
    } catch (e: IllegalArgumentException) {
        throw IllegalArgumentException("playready: locate LA element: ${e.message}")
    }
    val signedInfoSlice = try {
        extractElementSlice(challengeXml, "<SignedInfo ", "</SignedInfo>")
    } catch (e: IllegalArgumentException) {
        throw IllegalArgumentException("playready: locate SignedInfo element: ${e.message}")
    }

    var digestValue = ""
    var signatureValue = ""
    var publicKey = ""
    var certChainB64 = ""
    var nonceB64 = ""

    val tokenizer = PrXmlTokenizer(challengeXml)
    var stop = false
    while (!stop) {
        val tok = try {
            tokenizer.next()
        } catch (_: Exception) {
            break
        } ?: break
        if (tok is PrXmlStart) {
            val readText = {
                val sb = StringBuilder()
                var depth = 1
                while (depth > 0) {
                    val inner = try {
                        tokenizer.next()
                    } catch (_: Exception) {
                        null
                    } ?: break
                    when (inner) {
                        is PrXmlStart -> depth++
                        is PrXmlEnd -> depth--
                        is PrXmlText -> sb.append(inner.text)
                        else -> Unit
                    }
                }
                sb.toString().trim()
            }
            when (tok.local) {
                "DigestValue" -> digestValue = readText()
                "SignatureValue" -> signatureValue = readText()
                "PublicKey" -> publicKey = readText()
                "CertificateChain" -> certChainB64 = readText()
                "LicenseNonce" -> nonceB64 = readText()
            }
        }
    }

    val gotDigest = try {
        prBase64Decode(digestValue)
    } catch (_: IllegalArgumentException) {
        throw IllegalArgumentException("playready: invalid challenge DigestValue")
    }
    if (gotDigest.size != 32) throw IllegalArgumentException("playready: invalid challenge DigestValue")
    val wantDigest = sha256(laSlice)
    if (!gotDigest.contentEquals(wantDigest)) throw IllegalArgumentException("playready: challenge LA digest mismatch")

    val sigRaw = try {
        prBase64Decode(signatureValue)
    } catch (e: IllegalArgumentException) {
        throw IllegalArgumentException("playready: decode challenge SignatureValue: ${e.message}")
    }
    val pubRaw = try {
        prBase64Decode(publicKey)
    } catch (e: IllegalArgumentException) {
        throw IllegalArgumentException("playready: decode challenge PublicKey: ${e.message}")
    }
    val pub = decodeP256Point(pubRaw)
    if (!verifyEcdsaRaw(pub, signedInfoSlice, sigRaw)) {
        throw IllegalArgumentException("playready: invalid challenge ECDSA-P256 signature")
    }

    val wrmSlice = try {
        extractElementSlice(laSlice, "<WRMHEADER", "</WRMHEADER>")
    } catch (e: IllegalArgumentException) {
        throw IllegalArgumentException("playready: locate WRMHEADER in challenge: ${e.message}")
    }
    val hdr = parseWrmHeader(wrmSlice)

    var chain: BCertChain? = null
    if (certChainB64 != "") {
        val rawChain = try {
            prBase64Decode(certChainB64)
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException("playready: decode challenge CertificateChain: ${e.message}")
        }
        chain = parseBCertChain(rawChain)
    }
    val nonce = try {
        prBase64Decode(nonceB64)
    } catch (_: IllegalArgumentException) {
        ByteArray(0)
    }
    return VerifiedChallenge(header = hdr, certChain = chain, signingPublicKey = pub, nonce = nonce)
}
