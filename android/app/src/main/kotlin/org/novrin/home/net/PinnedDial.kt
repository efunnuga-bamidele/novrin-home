package org.novrin.home.net

import java.io.IOException
import java.net.Inet6Address
import java.net.InetAddress
import java.net.ProtocolException
import java.net.Proxy
import java.net.Socket
import java.security.MessageDigest
import java.security.cert.Certificate
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.X509ExtendedTrustManager
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.JsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.ConnectionSpec
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.novrin.home.core.Client
import org.novrin.home.core.Dial
import org.novrin.home.core.Problem
import org.novrin.home.core.ServerAddress
import org.novrin.home.core.Wire
import org.novrin.home.core.hex

/** Another certificate than the expected one; [seen] is its fingerprint. */
private class OtherCertificate(val seen: String) : CertificateException("another certificate")

/**
 * Accepts exactly one certificate, by the SHA-256 of its DER bytes; names, dates and authorities are not looked at.
 * Without an [expected] one it refuses every certificate and only says which it saw.
 */
private class Pin(private val expected: String?) : X509ExtendedTrustManager() {
    fun check(leaf: Certificate?) {
        val seen = MessageDigest.getInstance("SHA-256").digest((leaf ?: throw CertificateException("no certificate")).encoded).hex()
        if (seen != expected) throw OtherCertificate(seen)
    }
    override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?) = check(chain?.firstOrNull())
    override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?, socket: Socket?) = check(chain?.firstOrNull())
    override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?, engine: SSLEngine?) = check(chain?.firstOrNull())
    override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?) = throw CertificateException()
    override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?, socket: Socket?) = throw CertificateException()
    override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?, engine: SSLEngine?) = throw CertificateException()
    override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
}

/** HTTPS to servers known by their certificate, and to nothing else. */
class PinnedDial(private val timeoutMillis: Long = 8_000) : Dial {
    private companion object {
        const val LIMIT = 2_000_000L
        const val ZONED = "zoned.invalid"
    }

    /** No connection is kept: each request looks at the certificate anew, and none meets a connection the server closed. */
    private val base = OkHttpClient.Builder()
        .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
        .connectionSpecs(listOf(ConnectionSpec.MODERN_TLS))
        .protocols(listOf(Protocol.HTTP_1_1))
        .proxy(Proxy.NO_PROXY)
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .connectTimeout(timeoutMillis, TimeUnit.MILLISECONDS).readTimeout(timeoutMillis, TimeUnit.MILLISECONDS)
        .writeTimeout(timeoutMillis, TimeUnit.MILLISECONDS).callTimeout(timeoutMillis * 2, TimeUnit.MILLISECONDS)
        .build()

    override fun to(address: ServerAddress, fingerprint: String): Wire = wire(address, Pin(fingerprint))

    override suspend fun fingerprint(address: ServerAddress): String = try {
        wire(address, Pin(null)).call("hello", null, null)
        throw Problem.BadAnswer // cannot happen: that pin lets nothing through
    } catch (e: IOException) {
        e.other()?.seen ?: throw problem(e)
    }

    private fun wire(address: ServerAddress, pin: Pin) = PinnedWire(address, base.newBuilder()
        .sslSocketFactory(SSLContext.getInstance("TLS").apply { init(null, arrayOf(pin), null) }.socketFactory, pin)
        // The pin alone decides. Asked again here, because a resumed TLS session skips the trust manager.
        .hostnameVerifier { _, session -> try { pin.check(session.peerCertificates.firstOrNull()); true } catch (_: CertificateException) { false } catch (_: SSLPeerUnverifiedException) { false } }
        // Only one address is tried, so IPv4 first. OkHttp knows no IPv6 zones ("fe80::1%wlan0"), InetAddress does.
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> = Dns.SYSTEM.lookup(if (hostname == ZONED) address.host else hostname).sortedBy { it is Inet6Address }
        })
        .build())

    private class PinnedWire(private val address: ServerAddress, private val http: OkHttpClient) : Wire {
        private val zoned = '%' in address.host
        private val host = if (':' in address.host) "[${address.host}]" else address.host

        override suspend fun ask(path: String, token: String?, body: JsonObject?): String = try { call(path, token, body) } catch (e: IOException) { throw problem(e) }

        suspend fun call(path: String, token: String?, body: JsonObject?): String {
            val request = Request.Builder().url("https://${if (zoned) ZONED else host}:${address.port}/api/v1/$path".toHttpUrl())
            if (zoned) request.header("Host", "[${address.host.substringBefore('%')}]:${address.port}")
            if (token != null) request.header("Authorization", "Bearer $token")
            if (body != null) request.post(body.toString().toByteArray().toRequestBody("application/json".toMediaType()))
            return suspendCancellableCoroutine { done ->
                val call = http.newCall(request.build())
                done.invokeOnCancellation { call.cancel() }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) = done.resumeWithException(e)
                    override fun onResponse(call: Call, response: Response) {
                        val text = try { response.use(::read) } catch (e: IOException) { return done.resumeWithException(e) } catch (p: Problem) { return done.resumeWithException(p) }
                        done.resume(text)
                    }
                })
            }
        }

        private fun read(response: Response): String {
            val source = response.body!!.source()
            if (source.request(LIMIT + 1)) throw Problem.BadAnswer
            val text = source.readUtf8()
            return if (response.code == 200) text else throw Client.refusal(response.code, text)
        }
    }
}

private fun Throwable.other() = generateSequence(this) { it.cause }.take(10).filterIsInstance<OtherCertificate>().firstOrNull()

private fun problem(e: IOException): Problem = when {
    e.other() != null || e is SSLPeerUnverifiedException -> Problem.OtherCertificate
    e is SSLException || e is ProtocolException -> Problem.BadAnswer
    else -> Problem.NotReached
}
