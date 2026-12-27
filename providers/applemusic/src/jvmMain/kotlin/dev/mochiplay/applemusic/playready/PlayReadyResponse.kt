package dev.mochiplay.applemusic.playready

import java.security.MessageDigest

internal const val NS_SOAP = "http://schemas.xmlsoap.org/soap/envelope/"
internal const val C14N_URI = "http://www.w3.org/TR/2001/REC-xml-c14n-20010315"
internal const val NS_PROTOCOLS = "http://schemas.microsoft.com/DRM/2007/03/protocols"
internal const val NS_MESSAGES = "http://schemas.microsoft.com/DRM/2007/03/protocols/messages"
internal const val NS_XMLDSIG = "http://www.w3.org/2000/09/xmldsig#"
internal const val NS_XMLENC = "http://www.w3.org/2001/04/xmlenc#"
internal const val DEFAULT_CLIENT_VERSION = "10.0.16384.10011"

private class ResponseElement(val parent: String, val ns: String, val attr: String, val value: String)

private val responseProfile: Map<String, ResponseElement> = mapOf(
    "Envelope" to ResponseElement("", NS_SOAP, "", ""),
    "Body" to ResponseElement("Envelope", NS_SOAP, "", ""),
    "AcquireLicenseResponse" to ResponseElement("Body", NS_PROTOCOLS, "", ""),
    "AcquireLicenseResult" to ResponseElement("AcquireLicenseResponse", NS_PROTOCOLS, "", ""),
    "Response" to ResponseElement("AcquireLicenseResult", NS_MESSAGES, "", ""),
    "LicenseResponse" to ResponseElement("Response", NS_PROTOCOLS, "Id", "SignedData"),
    "Licenses" to ResponseElement("LicenseResponse", NS_PROTOCOLS, "", ""),
    "License" to ResponseElement("Licenses", NS_PROTOCOLS, "", ""),
    "LicenseNonce" to ResponseElement("LicenseResponse", NS_PROTOCOLS, "", ""),
    "SigningCertificateChain" to ResponseElement("LicenseResponse", NS_PROTOCOLS, "", ""),
    "Signature" to ResponseElement("Response", NS_XMLDSIG, "", ""),
    "SignedInfo" to ResponseElement("Signature", NS_XMLDSIG, "", ""),
    "CanonicalizationMethod" to ResponseElement("SignedInfo", NS_XMLDSIG, "Algorithm", C14N_URI),
    "SignatureMethod" to ResponseElement("SignedInfo", NS_XMLDSIG, "Algorithm", NS_PROTOCOLS + "#ecdsa-sha256"),
    "Reference" to ResponseElement("SignedInfo", NS_XMLDSIG, "URI", "#SignedData"),
    "DigestMethod" to ResponseElement("Reference", NS_XMLDSIG, "Algorithm", NS_PROTOCOLS + "#sha256"),
    "DigestValue" to ResponseElement("Reference", NS_XMLDSIG, "", ""),
    "SignatureValue" to ResponseElement("Signature", NS_XMLDSIG, "", ""),
)

/** Accumulates a canonical standalone fragment plus inherited namespace context. */
internal class SignedFragment {
    private val buf = StringBuilder()
    private var nsOffset = 0
    private var inherited = ""

    val length: Int get() = buf.length

    fun write(s: String) {
        buf.append(s)
    }

    fun writeChar(c: Char) {
        buf.append(c)
    }

    fun inherit(ancestors: List<PrXmlStart>) {
        val scope = LinkedHashMap<String, String>()
        for (elem in ancestors) {
            for (attr in elem.attrs) {
                if (attr.space == "xmlns" && attr.local != "xml") scope[attr.local] = attr.value
            }
        }
        val decl = StringBuilder()
        for (prefix in scope.keys.sorted()) {
            decl.append(" xmlns:").append(prefix).append("=\"").append(escapeNamespace(scope[prefix] ?: "")).append('"')
        }
        nsOffset = buf.length
        inherited = decl.toString()
    }

    fun bytes(): ByteArray = buf.toString().encodeToByteArray()

    fun inclusive(): ByteArray {
        if (inherited.isEmpty()) return bytes()
        return (buf.substring(0, nsOffset) + inherited + buf.substring(nsOffset)).encodeToByteArray()
    }
}

private fun escapeTextInto(fragment: SignedFragment, s: String) {
    for (c in s) {
        when (c) {
            '&' -> fragment.write("&amp;")
            '<' -> fragment.write("&lt;")
            '>' -> fragment.write("&gt;")
            '\r' -> fragment.write("&#xD;")
            else -> fragment.writeChar(c)
        }
    }
}

private fun escapeNamespace(s: String): String {
    val out = StringBuilder(s.length)
    for (c in s) {
        when (c) {
            '&' -> out.append("&amp;")
            '<' -> out.append("&lt;")
            '"' -> out.append("&quot;")
            '\t' -> out.append("&#x9;")
            '\n' -> out.append("&#xA;")
            '\r' -> out.append("&#xD;")
            else -> out.append(c)
        }
    }
    return out.toString()
}

internal class SignedResponse {
    val data = SignedFragment()
    val info = SignedFragment()
    val fields = LinkedHashMap<String, ByteArray>()
    val licenses = ArrayList<ByteArray>()
}

private fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

/**
 * Restricts XMLDSig verification to the PlayReady AcquireLicenseResponse
 * profile: every security-sensitive element has one exact parent and namespace;
 * only License may repeat. Canonicalizes the LicenseResponse and SignedInfo
 * standalone fragments while collecting scalar values in the same pass.
 */
internal fun parseSignedResponse(raw: ByteArray): SignedResponse {
    if (raw.size > (8 shl 20)) throw IllegalArgumentException("playready: oversized SOAP response")
    val result = SignedResponse()
    val seen = HashSet<String>()
    val tokenizer = PrXmlTokenizer(raw)
    val stack = ArrayList<PrXmlStart>()
    var fragment: SignedFragment? = null
    val text = StringBuilder()
    var scalar = false
    while (true) {
        val token = try {
            tokenizer.next()
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException("playready: decode signed SOAP: ${e.message}")
        } ?: break
        when (token) {
            is PrXmlStart -> {
                val name = token.local
                if (stack.size >= 32 || scalar) throw IllegalArgumentException("playready: invalid SOAP nesting")
                val parent = if (stack.isEmpty()) "" else stack[stack.size - 1].local
                val spec = responseProfile[name]
                if (spec != null) {
                    if (spec.parent != parent || spec.ns != token.space || (name in seen && name != "License")) {
                        throw IllegalArgumentException("playready: misplaced or duplicate $name")
                    }
                    seen.add(name)
                } else if (parent == "" || fragment === result.info || parent == "Signature" || parent == "Licenses") {
                    throw IllegalArgumentException("playready: unexpected SOAP element $name")
                }
                val start = name == "LicenseResponse" || name == "SignedInfo"
                if (name == "LicenseResponse") fragment = result.data
                if (name == "SignedInfo") fragment = result.info

                val attrNames = HashSet<String>()
                for (a in token.attrs) {
                    val key = a.space + "\u0000" + a.local
                    if (!attrNames.add(key)) throw IllegalArgumentException("playready: duplicate attribute on $name")
                    if (a.space == "" && a.local == "xmlns") continue
                    if (spec != null && spec.attr.isNotEmpty() && a.space == "" && a.local == spec.attr && a.value == spec.value) continue
                    if (fragment != null || a.space == XML_NAMESPACE_URI || a.local.equals("id", ignoreCase = true)) {
                        throw IllegalArgumentException("playready: unsupported attribute on $name")
                    }
                }
                if (spec != null && spec.attr.isNotEmpty() && ("\u0000" + spec.attr) !in attrNames) {
                    throw IllegalArgumentException("playready: missing ${spec.attr} on $name")
                }
                if (fragment != null) {
                    val ns = if (fragment === result.info) NS_XMLDSIG else NS_PROTOCOLS
                    val remaining = raw.copyOfRange(token.offset, raw.size)
                    val openPrefix = "<$name".encodeToByteArray()
                    val hasLiteralOpenTag = remaining.size >= openPrefix.size &&
                        openPrefix.indices.all { remaining[it] == openPrefix[it] }
                    if (token.space != ns || !hasLiteralOpenTag || remaining[openPrefix.size] == ':'.code.toByte()) {
                        throw IllegalArgumentException("playready: unsupported signed namespace on $name")
                    }
                    fragment.write("<$name")
                    if (start) {
                        fragment.write(" xmlns=\"$ns\"")
                        fragment.inherit(stack)
                    }
                    if (spec != null && spec.attr.isNotEmpty()) fragment.write(" ${spec.attr}=\"${spec.value}\"")
                    fragment.write(">")
                }
                when (name) {
                    "License", "LicenseNonce", "SigningCertificateChain", "SignatureValue", "DigestValue" -> {
                        scalar = true
                        text.setLength(0)
                    }
                }
                stack.add(token)
            }
            is PrXmlText -> {
                if (stack.isEmpty() && token.text.any { !prXmlIsSpace(it) }) {
                    throw IllegalArgumentException("playready: data outside SOAP")
                }
                if (fragment != null) escapeTextInto(fragment, token.text)
                if (scalar) text.append(token.text)
            }
            is PrXmlEnd -> {
                val name = token.local
                if (fragment != null) fragment.write("</$name>")
                if (name == "SignedInfo" || name == "LicenseResponse") fragment = null
                if (scalar) {
                    val value = try {
                        prBase64Decode(text.toString().trim(), strict = true)
                    } catch (_: IllegalArgumentException) {
                        throw IllegalArgumentException("playready: invalid base64 $name")
                    }
                    if (value.isEmpty()) throw IllegalArgumentException("playready: invalid base64 $name")
                    if (name == "License") result.licenses.add(value) else result.fields[name] = value
                    scalar = false
                }
                if (stack.isEmpty()) throw IllegalArgumentException("playready: unexpected SOAP end element")
                stack.removeAt(stack.size - 1)
            }
            is PrXmlProcInst -> {
                if (token.offset != 0 || token.target != "xml") {
                    throw IllegalArgumentException("playready: unsupported SOAP processing instruction")
                }
            }
            is PrXmlComment, is PrXmlDirective -> throw IllegalArgumentException("playready: unsupported SOAP markup")
        }
    }
    for (name in responseProfile.keys) {
        if (name !in seen) throw IllegalArgumentException("playready: missing SOAP $name")
    }
    return result
}

/** Verifies a signed SOAP AcquireLicenseResponse bound to [nonce] and [root]. */
internal fun verifyResponse(raw: ByteArray, nonce: ByteArray, root: P256PublicKey): List<ByteArray> {
    val r = parseSignedResponse(raw)
    // Use the same namespace context for both checks. Never mix a standalone
    // digest with in-document SignedInfo or vice versa.
    var info = r.info.bytes()
    val digestValue = r.fields["DigestValue"] ?: ByteArray(0)
    var digest = sha256(r.data.bytes())
    if (!digest.contentEquals(digestValue)) {
        digest = sha256(r.data.inclusive())
        if (!digest.contentEquals(digestValue)) throw IllegalArgumentException("playready: LicenseResponse digest mismatch")
        info = r.info.inclusive()
    }
    if (nonce.size != 16 || !nonce.contentEquals(r.fields["LicenseNonce"] ?: ByteArray(0))) {
        throw IllegalArgumentException("playready: license nonce mismatch")
    }
    val chain = try {
        parseBCertChainInternal(r.fields["SigningCertificateChain"] ?: ByteArray(0), root)
    } catch (e: IllegalArgumentException) {
        throw IllegalArgumentException("playready: response certificate chain: ${e.message}")
    }
    val leaf = chain.leaf() ?: throw IllegalArgumentException("playready: invalid response certificate type")
    if (leaf.certType != CERT_TYPE_SERVER && leaf.certType != CERT_TYPE_LICENSE_SIGNER) {
        throw IllegalArgumentException("playready: invalid response certificate type")
    }
    val signatureValue = r.fields["SignatureValue"] ?: ByteArray(0)
    for (key in leaf.keys) {
        if (key.hasUsage(KEY_USAGE_SIGN_RESPONSE) && verifyEcdsaRaw(key.publicKey, info, signatureValue)) {
            return r.licenses
        }
    }
    throw IllegalArgumentException("playready: no valid authorized response signature")
}

/**
 * Legacy unsigned SOAP extraction: returns every base64 `<License>` XMR blob.
 * Returns null when signature metadata is encountered so the caller must
 * authenticate the entire document (never skip descendants while detecting).
 */
internal fun extractLicensesFromSOAP(xmlBytes: ByteArray): List<ByteArray>? {
    val tokenizer = PrXmlTokenizer(xmlBytes)
    val out = ArrayList<ByteArray>()
    val body = StringBuilder()
    var inLicense = false
    var depth = 0
    while (true) {
        val token = try {
            tokenizer.next()
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException("playready: decode SOAP: ${e.message}")
        } ?: break
        when (token) {
            is PrXmlStart -> {
                depth++
                if (depth > 32 || inLicense) throw IllegalArgumentException("playready: invalid SOAP nesting")
                when (token.local) {
                    "Signature", "SignedInfo", "SignatureValue", "SigningCertificateChain" -> return null
                    "License" -> {
                        inLicense = true
                        body.setLength(0)
                    }
                }
            }
            is PrXmlText -> if (inLicense) body.append(token.text)
            is PrXmlEnd -> {
                depth--
                if (inLicense) {
                    val raw = try {
                        prBase64Decode(body.toString().trim())
                    } catch (_: IllegalArgumentException) {
                        throw IllegalArgumentException("playready: invalid base64 XMR license")
                    }
                    if (raw.isEmpty()) throw IllegalArgumentException("playready: invalid base64 XMR license")
                    out.add(raw)
                    inLicense = false
                }
            }
            else -> Unit
        }
    }
    if (out.isEmpty()) throw IllegalArgumentException("playready: SOAP response contains no License elements")
    return out
}
