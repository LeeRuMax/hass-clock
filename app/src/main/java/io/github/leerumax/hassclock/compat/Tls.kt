package io.github.leerumax.hassclock.compat

import android.content.Context
import android.os.Build
import android.util.Log
import io.github.leerumax.hassclock.R
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory

/**
 * TLS backport for Android 5.x – 7.0.
 *
 * - Android < 7.1.1 (API 25) does not ship the Let's Encrypt roots (ISRG Root X1/X2).
 *   Since the DST Root CA X3 cross-sign was retired, every Let's Encrypt certificate
 *   (Nabu Casa remote URL, DuckDNS + LE, most reverse proxies…) fails on those devices.
 *   We therefore trust the system store PLUS the two bundled ISRG roots.
 * - TLS 1.2 is explicitly enabled on every socket (it is supported but not always
 *   enabled by default on some Lollipop OEM builds).
 *
 * On API 25+ nothing changes: the platform default factory is used.
 */
object Tls {
    private const val TAG = "HassClockTls"

    @Volatile
    private var factory: SSLSocketFactory? = null

    private val needsBackport: Boolean get() = Build.VERSION.SDK_INT < 25

    /** Call once from Application.onCreate(). Makes every HttpsURLConnection use the backport. */
    fun install(context: Context) {
        if (!needsBackport) return
        runCatching {
            val f = buildFactory(context.applicationContext)
            factory = f
            HttpsURLConnection.setDefaultSSLSocketFactory(f)
        }.onFailure { Log.w(TAG, "TLS backport init failed, using platform defaults", it) }
    }

    @Volatile
    private var trustManager: javax.net.ssl.X509TrustManager? = null

    fun socketFactory(): SSLSocketFactory =
        factory ?: (SSLSocketFactory.getDefault() as SSLSocketFactory)

    /** Backport trust manager (system CAs + ISRG roots), or null when the platform default is used. */
    fun backportTrustManager(): javax.net.ssl.X509TrustManager? = trustManager

    /** Backport socket factory, or null when the platform default is used. */
    fun backportSocketFactory(): SSLSocketFactory? = factory

    /**
     * Opens a TLS socket the safe way on every API level:
     * TCP connect with timeout, then wrap with the hostname so SNI is sent, then
     * handshake and verify the hostname (SSLSocketFactory does not do that by itself).
     */
    fun connect(host: String, port: Int, timeoutMs: Int): Socket {
        val plain = Socket()
        try {
            plain.connect(InetSocketAddress(host, port), timeoutMs)
            val ssl = socketFactory().createSocket(plain, host, port, true) as SSLSocket
            enableModernProtocols(ssl)
            ssl.soTimeout = timeoutMs.coerceAtLeast(5_000)
            ssl.startHandshake()
            val ok = HttpsURLConnection.getDefaultHostnameVerifier().verify(host, ssl.session)
            if (!ok) {
                runCatching { ssl.close() }
                throw javax.net.ssl.SSLPeerUnverifiedException("Hostname $host not verified")
            }
            return ssl
        } catch (t: Throwable) {
            runCatching { plain.close() }
            throw t
        }
    }

    private fun enableModernProtocols(s: SSLSocket) {
        val wanted = s.supportedProtocols.filter { it == "TLSv1.2" || it == "TLSv1.3" }
        if (wanted.isNotEmpty()) {
            val enabled = (s.enabledProtocols.toSet() + wanted).toTypedArray()
            runCatching { s.enabledProtocols = enabled }
        }
    }

    private fun buildFactory(context: Context): SSLSocketFactory {
        val cf = CertificateFactory.getInstance("X.509")
        val ks = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null) }

        // 1. All system (and user-installed) CAs.
        val system = KeyStore.getInstance("AndroidCAStore").apply { load(null, null) }
        var i = 0
        for (alias in system.aliases()) {
            val cert = system.getCertificate(alias) ?: continue
            ks.setCertificateEntry("sys_${i++}", cert)
        }
        // 2. Bundled Let's Encrypt roots.
        for ((name, res) in listOf("isrg_x1" to R.raw.isrg_root_x1, "isrg_x2" to R.raw.isrg_root_x2)) {
            runCatching {
                context.resources.openRawResource(res).use { input ->
                    ks.setCertificateEntry(name, cf.generateCertificate(input) as X509Certificate)
                }
            }.onFailure { Log.w(TAG, "Could not load $name", it) }
        }

        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(ks) }
        trustManager = tmf.trustManagers.filterIsInstance<javax.net.ssl.X509TrustManager>().firstOrNull()
        val ctx = SSLContext.getInstance("TLS").apply { init(null, tmf.trustManagers, null) }
        return Tls12SocketFactory(ctx.socketFactory)
    }

    /** Delegating factory that forces TLS 1.2 on for every socket it creates. */
    private class Tls12SocketFactory(private val d: SSLSocketFactory) : SSLSocketFactory() {
        override fun getDefaultCipherSuites(): Array<String> = d.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = d.supportedCipherSuites
        private fun p(s: Socket): Socket = s.also { if (it is SSLSocket) enableModernProtocols(it) }
        override fun createSocket(): Socket = p(d.createSocket())
        override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket =
            p(d.createSocket(s, host, port, autoClose))
        override fun createSocket(host: String, port: Int): Socket = p(d.createSocket(host, port))
        override fun createSocket(host: String, port: Int, localHost: java.net.InetAddress, localPort: Int): Socket =
            p(d.createSocket(host, port, localHost, localPort))
        override fun createSocket(host: java.net.InetAddress, port: Int): Socket = p(d.createSocket(host, port))
        override fun createSocket(address: java.net.InetAddress, port: Int, localAddress: java.net.InetAddress, localPort: Int): Socket =
            p(d.createSocket(address, port, localAddress, localPort))
    }
}
