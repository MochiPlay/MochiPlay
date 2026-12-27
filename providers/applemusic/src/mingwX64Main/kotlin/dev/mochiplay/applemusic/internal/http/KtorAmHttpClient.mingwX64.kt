@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package dev.mochiplay.applemusic.internal.http

import dev.mochiplay.applemusic.internal.crypto.APPLE_ROOTS_PEM
import dev.mochiplay.applemusic.internal.crypto.decodePemCertificates
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.winhttp.WinHttp
import io.ktor.http.Url
import kotlinx.cinterop.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import platform.posix.memcpy
import platform.posix.memset
import platform.windows.*
import platform.winhttp.*
import platform.winhttp.HINTERNET
import platform.winhttp.SECURITY_FLAG_IGNORE_UNKNOWN_CA

private const val WINHTTP_ACCESS_TYPE_AUTOMATIC_PROXY_COMPAT = 4u

internal actual fun createPlatformKtorEngine(forAppleGsa: Boolean): HttpClientEngine =
    WinHttp.create {}

/**
 * Apple GSA hosts (`gsa.apple.com`, `gsas.apple.com`, etc.) chain to Apple Root CA, which is
 * not present in the default Windows Root store. Keep hostname, date, and usage validation
 * strictly enabled in SChannel, ignore only `UNKNOWN_CA` on the WinHTTP handle, and then verify
 * the server certificate chain explicitly against the system store + the 3 embedded Apple Root CAs.
 */
internal actual suspend fun executePlatformAppleGsa(request: AmRequest, stream: Boolean): AmResponse? =
    withContext(Dispatchers.IO) {
        executeWinHttpGsa(request, stream)
    }

private val appleRootDerList: List<ByteArray> by lazy {
    val certs = decodePemCertificates(APPLE_ROOTS_PEM)
    check(certs.size == 3) { "Expected 3 embedded Apple Root CA certificates" }
    certs
}

private fun verifyAppleRootChain(hRequest: HINTERNET?, host: String): Boolean = memScoped {
    val certPtrVar = alloc<CPointerVar<CERT_CONTEXT>>()
    val certPtrSize = alloc<UIntVar>()
    certPtrSize.value = sizeOf<CPointerVar<CERT_CONTEXT>>().toUInt()
    if (WinHttpQueryOption(hRequest, WINHTTP_OPTION_SERVER_CERT_CONTEXT.toUInt(), certPtrVar.ptr, certPtrSize.ptr) == 0) {
        return@memScoped false
    }
    val leafCert = certPtrVar.value ?: return@memScoped false
    try {
        // First try default system trust engine.
        if (verifyChainWithEngine(leafCert, host, null)) return@memScoped true
        // Fall back to an in-memory root store containing strictly the 3 embedded Apple Root CAs.
        val rootStore = CertOpenStore(
            CERT_STORE_PROV_MEMORY.toLong().toCPointer(),
            0u,
            0u,
            0u,
            null,
        ) ?: return@memScoped false
        try {
            for (der in appleRootDerList) {
                der.usePinned { pinned ->
                    if (CertAddEncodedCertificateToStore(
                            rootStore,
                            (X509_ASN_ENCODING or PKCS_7_ASN_ENCODING).toUInt(),
                            pinned.addressOf(0).reinterpret(),
                            der.size.toUInt(),
                            CERT_STORE_ADD_REPLACE_EXISTING.toUInt(),
                            null,
                        ) == 0
                    ) {
                        return@memScoped false
                    }
                }
            }
            val cfg = alloc<CERT_CHAIN_ENGINE_CONFIG>()
            memset(cfg.ptr, 0, sizeOf<CERT_CHAIN_ENGINE_CONFIG>().convert())
            cfg.cbSize = sizeOf<CERT_CHAIN_ENGINE_CONFIG>().toUInt()
            cfg.hExclusiveRoot = rootStore
            val engineVar = alloc<HCERTCHAINENGINEVar>()
            if (CertCreateCertificateChainEngine(cfg.ptr, engineVar.ptr) == 0) return@memScoped false
            val engine = engineVar.value ?: return@memScoped false
            try {
                verifyChainWithEngine(leafCert, host, engine)
            } finally {
                CertFreeCertificateChainEngine(engine)
            }
        } finally {
            CertCloseStore(rootStore, 0u)
        }
    } finally {
        CertFreeCertificateContext(leafCert)
    }
}

private fun verifyChainWithEngine(leafCert: CPointer<CERT_CONTEXT>, host: String, engine: HCERTCHAINENGINE?): Boolean = memScoped {
    val chainPara = alloc<CERT_CHAIN_PARA>()
    memset(chainPara.ptr, 0, sizeOf<CERT_CHAIN_PARA>().convert())
    chainPara.cbSize = sizeOf<CERT_CHAIN_PARA>().toUInt()
    val chainCtxVar = alloc<CPointerVar<CERT_CHAIN_CONTEXT>>()
    if (CertGetCertificateChain(
            engine,
            leafCert,
            null,
            leafCert.pointed.hCertStore,
            chainPara.ptr,
            0u,
            null,
            chainCtxVar.ptr,
        ) == 0
    ) {
        return@memScoped false
    }
    val chainCtx = chainCtxVar.value ?: return@memScoped false
    try {
        val sslPara = alloc<SSL_EXTRA_CERT_CHAIN_POLICY_PARA>()
        memset(sslPara.ptr, 0, sizeOf<SSL_EXTRA_CERT_CHAIN_POLICY_PARA>().convert())
        sslPara.cbSize = sizeOf<SSL_EXTRA_CERT_CHAIN_POLICY_PARA>().toUInt()
        sslPara.dwAuthType = AUTHTYPE_SERVER.toUInt()
        sslPara.pwszServerName = host.wcstr.ptr

        val policyPara = alloc<CERT_CHAIN_POLICY_PARA>()
        memset(policyPara.ptr, 0, sizeOf<CERT_CHAIN_POLICY_PARA>().convert())
        policyPara.cbSize = sizeOf<CERT_CHAIN_POLICY_PARA>().toUInt()
        policyPara.pvExtraPolicyPara = sslPara.ptr

        val policyStatus = alloc<CERT_CHAIN_POLICY_STATUS>()
        memset(policyStatus.ptr, 0, sizeOf<CERT_CHAIN_POLICY_STATUS>().convert())
        policyStatus.cbSize = sizeOf<CERT_CHAIN_POLICY_STATUS>().toUInt()

        if (CertVerifyCertificateChainPolicy(CERT_CHAIN_POLICY_SSL.toLong().toCPointer(), chainCtx, policyPara.ptr, policyStatus.ptr) == 0) {
            return@memScoped false
        }
        policyStatus.dwError == 0u
    } finally {
        CertFreeCertificateChain(chainCtx)
    }
}

private fun executeWinHttpGsa(req: AmRequest, stream: Boolean): AmResponse {
    val parsed = Url(req.url)
    val host = parsed.host
    val port = (if (parsed.specifiedPort != 0) parsed.specifiedPort else parsed.protocol.defaultPort).toUShort()
    val pathAndQuery = buildString {
        append(parsed.encodedPath.ifEmpty { "/" })
        if (parsed.encodedQuery.isNotEmpty()) {
            append('?')
            append(parsed.encodedQuery)
        }
    }
    val session = WinHttpOpen(
        "MochiPlay/1.0",
        WINHTTP_ACCESS_TYPE_AUTOMATIC_PROXY_COMPAT,
        null,
        null,
        0u,
    ) ?: throw AmHttpException(0, "<URL>", "WinHttpOpen failed (${GetLastError()})")

    val connectTimeout = req.options.connectTimeoutMs.coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
    val rwTimeout = req.options.timeoutMs.coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
    WinHttpSetTimeouts(session, connectTimeout, connectTimeout, rwTimeout, rwTimeout)

    var hConnect: HINTERNET? = null
    var hRequest: HINTERNET? = null
    var handedOff = false
    try {
        hConnect = WinHttpConnect(session, host, port, 0u)
            ?: throw AmHttpException(0, "<URL>", "WinHttpConnect failed (${GetLastError()})")
        hRequest = WinHttpOpenRequest(
            hConnect,
            req.method,
            pathAndQuery,
            null,
            null,
            null,
            WINHTTP_FLAG_SECURE.toUInt(),
        ) ?: throw AmHttpException(0, "<URL>", "WinHttpOpenRequest failed (${GetLastError()})")

        // Disable automatic redirects so KtorAmHttpClient owns redirect validation.
        memScoped {
            val disable = alloc<UIntVar>().apply { value = WINHTTP_DISABLE_REDIRECTS.toUInt() }
            WinHttpSetOption(hRequest, WINHTTP_OPTION_DISABLE_FEATURE.toUInt(), disable.ptr, sizeOf<UIntVar>().toUInt())
            // Only ignore UNKNOWN_CA so SChannel continues validating hostname, expiry, and usage.
            val secFlags = alloc<UIntVar>().apply { value = SECURITY_FLAG_IGNORE_UNKNOWN_CA.toUInt() }
            WinHttpSetOption(hRequest, WINHTTP_OPTION_SECURITY_FLAGS.toUInt(), secFlags.ptr, sizeOf<UIntVar>().toUInt())
        }

        val headerBlock = buildString {
            for ((k, v) in req.headers) {
                append(k).append(": ").append(v).append("\r\n")
            }
        }
        val bodyBytes = req.body
        val sent = if (bodyBytes != null && bodyBytes.isNotEmpty()) {
            bodyBytes.usePinned { pinned ->
                WinHttpSendRequest(
                    hRequest,
                    headerBlock.ifEmpty { null },
                    if (headerBlock.isEmpty()) 0u else (-1).toUInt(),
                    pinned.addressOf(0),
                    bodyBytes.size.toUInt(),
                    bodyBytes.size.toUInt(),
                    0u,
                )
            }
        } else {
            WinHttpSendRequest(
                hRequest,
                headerBlock.ifEmpty { null },
                if (headerBlock.isEmpty()) 0u else (-1).toUInt(),
                null,
                0u,
                0u,
                0u,
            )
        }
        if (sent == 0) {
            throw AmHttpException(0, "<URL>", "WinHttpSendRequest failed (${GetLastError()})")
        }
        if (!verifyAppleRootChain(hRequest, host)) {
            throw AmHttpException(0, "<URL>", "TLS certificate verification failed for Apple GSA host", nonRetryable = true)
        }
        if (WinHttpReceiveResponse(hRequest, null) == 0) {
            throw AmHttpException(0, "<URL>", "WinHttpReceiveResponse failed (${GetLastError()})")
        }

        val statusCode = memScoped {
            val code = alloc<UIntVar>()
            val size = alloc<UIntVar>().apply { value = sizeOf<UIntVar>().toUInt() }
            WinHttpQueryHeaders(
                hRequest,
                (WINHTTP_QUERY_STATUS_CODE or WINHTTP_QUERY_FLAG_NUMBER).toUInt(),
                null,
                code.ptr,
                size.ptr,
                null,
            )
            code.value.toInt()
        }
        val rawHeaders = queryRawHeaders(hRequest)
        val lines = rawHeaders.split("\r\n").filter { it.isNotEmpty() }
        val statusMessage = lines.firstOrNull()?.let { first ->
            val sp1 = first.indexOf(' ')
            if (sp1 >= 0) {
                val sp2 = first.indexOf(' ', sp1 + 1)
                if (sp2 >= 0) first.substring(sp2 + 1).trim() else ""
            } else ""
        }.orEmpty()
        val headersMap = mutableMapOf<String, MutableList<String>>()
        for (line in lines.drop(1)) {
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            val k = line.substring(0, colon).trim()
            val v = line.substring(colon + 1).trim()
            headersMap.getOrPut(k) { mutableListOf() }.add(v)
        }

        val closeAll: () -> Unit = {
            WinHttpCloseHandle(hRequest)
            WinHttpCloseHandle(hConnect)
            WinHttpCloseHandle(session)
        }
        val readChunk: (ByteArray, Int, Int) -> Int = { buf, off, len ->
            if (len <= 0) 0
            else memScoped {
                val read = alloc<UIntVar>()
                val ok = buf.usePinned { pinned ->
                    WinHttpReadData(hRequest, pinned.addressOf(off), len.toUInt(), read.ptr)
                }
                if (ok == 0) {
                    throw AmHttpException(0, "<URL>", "WinHttpReadData failed (${GetLastError()})")
                }
                if (read.value == 0u) -1 else read.value.toInt()
            }
        }
        handedOff = true
        val amResp = AmResponse(statusCode, statusMessage, headersMap, req.url, closeableStream = closeAll, readChunk = readChunk)
        if (stream) return amResp
        return try {
            val body = if (req.method.equals("HEAD", true) || statusCode in 100..199 || statusCode == 204 || statusCode == 304) {
                ByteArray(0)
            } else {
                amResp.readAllBytes()
            }
            AmResponse(statusCode, statusMessage, headersMap, req.url, body)
        } finally {
            amResp.close()
        }
    } finally {
        if (!handedOff) {
            if (hRequest != null) WinHttpCloseHandle(hRequest)
            if (hConnect != null) WinHttpCloseHandle(hConnect)
            WinHttpCloseHandle(session)
        }
    }
}

private fun queryRawHeaders(hRequest: HINTERNET?): String = memScoped {
    val size = alloc<UIntVar>().apply { value = 0u }
    WinHttpQueryHeaders(hRequest, WINHTTP_QUERY_RAW_HEADERS_CRLF.toUInt(), null, null, size.ptr, null)
    val bytes = size.value.toInt()
    if (bytes <= 0) return@memScoped ""
    val chars = (bytes / 2) + 2
    val buf = allocArray<UShortVar>(chars)
    size.value = (chars * 2).toUInt()
    if (WinHttpQueryHeaders(hRequest, WINHTTP_QUERY_RAW_HEADERS_CRLF.toUInt(), null, buf, size.ptr, null) == 0) {
        return@memScoped ""
    }
    buf.toKString()
}
