package dev.mochiplay.applemusic.internal.http

import dev.mochiplay.applemusic.internal.crypto.appleTrustManager
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.okhttp.OkHttp
import javax.net.ssl.SSLContext

internal actual fun createPlatformKtorEngine(forAppleGsa: Boolean): HttpClientEngine =
    OkHttp.create {
        config {
            followRedirects(false)
            followSslRedirects(false)
            if (forAppleGsa) {
                val tm = appleTrustManager()
                val ctx = SSLContext.getInstance("TLS").apply { init(null, arrayOf(tm), null) }
                sslSocketFactory(ctx.socketFactory, tm)
            }
        }
    }

internal actual suspend fun executePlatformAppleGsa(request: AmRequest, stream: Boolean): AmResponse? = null

internal actual fun allocateResponseBuffer(size: Int): ByteArray = ByteArray(size)
