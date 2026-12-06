package org.friesoft.porturl.data.auth

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLSession
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import java.lang.reflect.Proxy

class SslUtilsTest {

    private val testCaPem = """
        -----BEGIN CERTIFICATE-----
        MIIBZDCCAQqgAwIBAgIUJ/Fz+CrOWyPiX46FrYp3Cexui4swCgYIKoZIzj0EAwIw
        GDEWMBQGA1UEAwwNdGVzdC1sb2NhbC1jYTAeFw0yNjEyMDYxMDU4NDBaFw0zNjEy
        MDMxMDU4NDBaMBgxFjAUBgNVBAMMDXRlc3QtbG9jYWwtY2EwWTATBgcqhkjOPQIB
        BggqhkjOPQMBBwNCAAQXrBSQPhVS0uRx2NLcs3aB3jb24EawO4QhvbDT61ncOHPI
        8+0xV6r0odQ8PxRC1ZXfcyPRjcMi7baFWS98mG6sozIwMDAdBgNVHQ4EFgQUl+HL
        P6Ap2f0sUNgTgp7BDK4HLG8wDwYDVR0TAQH/BAUwAwEB/zAKBggqhkjOPQQDAgNI
        ADBFAiAv01XyFpfCKFyNftvdfi4X+VfTTrQEvhcoF+dRIB289QIhANDjhwCcW277
        Y+qg+AxWlBGaOxHsVF/uBSXMrPtKFCV0
        -----END CERTIFICATE-----
    """.trimIndent()

    private fun dummySession(): SSLSession = Proxy.newProxyInstance(
        SSLSession::class.java.classLoader,
        arrayOf(SSLSession::class.java)
    ) { _, _, _ -> null } as SSLSession

    @Test
    fun `createCombinedTrustManager trusts both system CAs and local CA`() {
        val cf = CertificateFactory.getInstance("X.509")
        val localCa = cf.generateCertificate(ByteArrayInputStream(testCaPem.toByteArray())) as X509Certificate

        val systemTmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
            init(null as KeyStore?)
        }
        val systemTrustManager = systemTmf.trustManagers.first { it is X509TrustManager } as X509TrustManager

        val combined = SslUtils.createCombinedTrustManager(localCa)
        val combinedIssuers = combined.acceptedIssuers.toSet()

        assertTrue("Combined trust manager must include local CA", localCa in combinedIssuers)
        assertTrue(
            "Combined trust manager must include all system CAs",
            combinedIssuers.containsAll(systemTrustManager.acceptedIssuers.toList())
        )
    }

    @Test
    fun `createHostnameVerifier allows local dev hosts and delegates remote hosts`() {
        val session = dummySession()
        val acceptingDelegate = HostnameVerifier { hostname, _ -> hostname == "testbackend.friehome.net" }
        val verifier = SslUtils.createHostnameVerifier(acceptingDelegate)

        assertTrue(verifier.verify("localhost", session))
        assertTrue(verifier.verify("10.0.2.2", session))
        assertTrue(verifier.verify("127.0.0.1", session))
        assertTrue(verifier.verify("testbackend.friehome.net", session))
        assertFalse(verifier.verify("evil.example.com", session))
    }
}
