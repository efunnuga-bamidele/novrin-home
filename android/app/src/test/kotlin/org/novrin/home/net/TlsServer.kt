package org.novrin.home.net

import java.io.Closeable
import java.net.InetAddress
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.novrin.home.core.ServerAddress
import org.novrin.home.core.hex

/** A bare HTTPS server on this computer. It counts what arrives after the handshake, and answers each request with [answer]. */
class TlsServer(port: Int = 0, val answer: (request: String) -> String?) : Closeable {
    private val certificate = HeldCertificate.Builder().ecdsa256().commonName("any name").build()
    val fingerprint = MessageDigest.getInstance("SHA-256").digest(certificate.certificate.encoded).hex()
    private val socket = HandshakeCertificates.Builder().heldCertificate(certificate).build().sslContext().serverSocketFactory
        .createServerSocket(port, 50, InetAddress.getByName("127.0.0.1")) as SSLServerSocket
    val address = ServerAddress.of("127.0.0.1", socket.localPort)!!
    val connections = AtomicInteger()
    /** Connections that are over, so that nothing more can arrive on them. */
    val ended = AtomicInteger()
    val bytes = AtomicInteger()
    val requests = CopyOnWriteArrayList<String>()

    init {
        thread(isDaemon = true) {
            while (!socket.isClosed) {
                val s = try { socket.accept() as SSLSocket } catch (_: Exception) { break }
                connections.incrementAndGet()
                thread(isDaemon = true) { try { s.use(::serve) } catch (_: Exception) { } finally { ended.incrementAndGet() } }
            }
        }
    }

    private fun serve(s: SSLSocket) {
        s.soTimeout = 5_000
        val seen = StringBuilder()
        val buffer = ByteArray(8192)
        while (true) {
            val n = s.inputStream.read(buffer)
            if (n < 0) return
            bytes.addAndGet(n)
            seen.append(String(buffer, 0, n))
            val head = seen.indexOf("\r\n\r\n")
            val length = Regex("(?i)content-length: (\\d+)").find(seen)?.groupValues?.get(1)?.toInt() ?: 0
            if (head < 0 || seen.length < head + 4 + length) continue
            requests += seen.toString()
            val reply = answer(seen.toString())
            if (reply == null) { while (s.inputStream.read() >= 0) Unit; return }
            s.outputStream.write(reply.toByteArray())
            return
        }
    }

    fun waitForEnd() { val until = System.nanoTime() + 5_000_000_000; while (ended.get() < connections.get() && System.nanoTime() < until) Thread.sleep(10) }
    override fun close() = socket.close()

    companion object {
        fun http(body: String, status: String = "200 OK", more: String = "") = "HTTP/1.1 $status\r\nContent-Length: ${body.toByteArray().size}\r\n${more}Connection: close\r\n\r\n$body"
    }
}
