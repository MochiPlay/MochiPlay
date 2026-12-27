package dev.mochiplay.applemusic.internal.crypto

import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

private fun manager(store: KeyStore?) = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
    init(store)
}.trustManagers.filterIsInstance<X509TrustManager>().first()

/** Use this trust store only for the intended Apple hosts. Hostname verification stays enabled. */
private val combined by lazy {
    val system = manager(null)
    val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null) }
    val factory = CertificateFactory.getInstance("X.509")
    val roots = factory.generateCertificates(APPLE_ROOTS_PEM.byteInputStream())
    check(roots.size == 3)
    roots.forEachIndexed { i, cert -> store.setCertificateEntry("apple-root-$i", cert) }
    val apple = manager(store)
    object : X509TrustManager {
        override fun getAcceptedIssuers() = system.acceptedIssuers + apple.acceptedIssuers
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = system.checkClientTrusted(chain, authType)
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
            try { system.checkServerTrusted(chain, authType) } catch (_: CertificateException) {
                apple.checkServerTrusted(chain, authType)
            }
        }
    }
}

private val appleFactory by lazy {
    SSLContext.getInstance("TLS").apply {
        init(null, arrayOf(appleTrustManager()), null)
    }.socketFactory
}

fun appleTrustManager(): X509TrustManager = combined
fun appleSslSocketFactory(): SSLSocketFactory = appleFactory
