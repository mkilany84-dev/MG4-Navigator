package com.mkilany.mg4nav

import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.TlsVersion
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * 1.39: HTTPS clients for search and routing.
 * plain()     = the system client, exactly as before (this unit's own TLS 1.2 stack and certificate store).
 * conscrypt() = the same but with the bundled Conscrypt library, which speaks TLS 1.3. The public OSM routing
 *               servers accept TLS 1.3 only and this Android 9 unit has none. Certificate and host name
 *               checks stay fully on (Conscrypt's own verifier over the system certificate store).
 */
object Tls {
    @Volatile var conscryptNote = "not tried"

    private fun base(): OkHttpClient.Builder = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS)

    fun plain(): OkHttpClient = base().build()

    fun tls12(): OkHttpClient = base().connectionSpecs(listOf(ConnectionSpec.Builder(ConnectionSpec.COMPATIBLE_TLS).tlsVersions(TlsVersion.TLS_1_2).build())).build()

    /** Null when Conscrypt cannot load on this unit (then callers keep the old behaviour). */
    val conscrypt: OkHttpClient? by lazy {
        try {
            // 1.40: Android's Conscrypt registers no TrustManagerFactory (Platform.provideTrustManagerByDefault() is
            // false), so TrustManagerFactory.getInstance("X509", prov) threw NoSuchAlgorithmException and the fallback
            // never ran. Take the trust manager from the platform's default provider, and build the TLS 1.3 context on
            // Conscrypt. Certificate and host name checks stay fully on, over the system certificate store.
            org.conscrypt.Conscrypt.checkAvailability()
            val prov = org.conscrypt.Conscrypt.newProvider()
            val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            tmf.init(null as java.security.KeyStore?)
            val tm = tmf.trustManagers.filterIsInstance<X509TrustManager>().first()
            val sc = SSLContext.getInstance("TLSv1.3", prov)
            sc.init(null, arrayOf(tm), null)
            conscryptNote = "Conscrypt loaded (TLS 1.3)"
            base().sslSocketFactory(sc.socketFactory, tm).protocols(listOf(Protocol.HTTP_1_1)).build()
        } catch (e: Throwable) {
            conscryptNote = "Conscrypt failed: " + e.javaClass.simpleName + " " + (e.message ?: "").take(80)
            null
        }
    }
}
