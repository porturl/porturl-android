package org.friesoft.porturl.data.auth

import android.content.Context
import android.util.Log
import okhttp3.OkHttpClient
import java.io.InputStream
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

object SslUtils {

    private val LOCAL_HOSTS = setOf("localhost", "10.0.2.2", "127.0.0.1")

    @android.annotation.SuppressLint("DiscouragedApi")
    fun applySelfSignedTrust(context: Context, builder: OkHttpClient.Builder) {
        val resId = context.resources.getIdentifier("local_ca", "raw", context.packageName)
        if (resId == 0) {
            Log.d("SslUtils", "Resource R.raw.local_ca not found, skipping self-signed trust configuration.")
            return
        }

        try {
            val cf = CertificateFactory.getInstance("X.509")
            val caInput: InputStream = context.resources.openRawResource(resId)
            val ca: X509Certificate = caInput.use {
                cf.generateCertificate(it) as X509Certificate
            }

            val combinedTrustManager = createCombinedTrustManager(ca)
            val sslContext = SSLContext.getInstance("TLSv1.3").apply {
                init(null, arrayOf<TrustManager>(combinedTrustManager), null)
            }

            builder.sslSocketFactory(sslContext.socketFactory, combinedTrustManager)
            builder.hostnameVerifier(createHostnameVerifier())

            Log.d("SslUtils", "Successfully applied self-signed trust alongside system CAs")
        } catch (e: Exception) {
            Log.e("SslUtils", "Failed to apply self-signed trust", e)
        }
    }

    internal fun createCombinedTrustManager(ca: X509Certificate): X509TrustManager {
        val tmfAlgorithm = TrustManagerFactory.getDefaultAlgorithm()
        val systemTmf = TrustManagerFactory.getInstance(tmfAlgorithm).apply {
            init(null as KeyStore?)
        }
        val systemTrustManager = systemTmf.trustManagers.first { it is X509TrustManager } as X509TrustManager

        val combinedKeyStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            systemTrustManager.acceptedIssuers.forEachIndexed { index, cert ->
                setCertificateEntry("system_$index", cert)
            }
            setCertificateEntry("local_ca", ca)
        }

        val combinedTmf = TrustManagerFactory.getInstance(tmfAlgorithm).apply {
            init(combinedKeyStore)
        }
        return combinedTmf.trustManagers.first { it is X509TrustManager } as X509TrustManager
    }

    internal fun createHostnameVerifier(
        delegate: HostnameVerifier = HttpsURLConnection.getDefaultHostnameVerifier()
    ): HostnameVerifier = HostnameVerifier { hostname, session ->
        hostname in LOCAL_HOSTS || delegate.verify(hostname, session)
    }
}
