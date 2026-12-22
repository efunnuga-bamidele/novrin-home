package org.novrin.home.net

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.novrin.home.core.Client
import org.novrin.home.core.Problem
import org.novrin.home.core.Proof
import org.novrin.home.core.fixture
import org.novrin.home.core.parseObject
import org.novrin.home.core.text
import org.novrin.home.net.TlsServer.Companion.http

class PinnedDialTest {
    private val token = "secret-token"
    private val code = "7K3QMX9T2B"
    private val dial = PinnedDial(3_000)
    private fun client(s: TlsServer, fingerprint: String = s.fingerprint, dial: PinnedDial = this.dial) = Client(dial.to(s.address, fingerprint), token)
    private fun problem(want: Problem, ask: suspend () -> Unit) = assertEquals(want, assertThrows<Problem> { runBlocking { ask() } })
    private fun good() = TlsServer { http(fixture("status.json")) }

    @Test fun `the right certificate is answered`() = good().use { s ->
        val c = client(s)
        repeat(3) { assertEquals("novrin-server", runBlocking { c.status() }.serverName) }
        assertTrue(s.requests.all { it.startsWith("GET /api/v1/status HTTP/1.1\r\n") && "Authorization: Bearer $token\r\n" in it })
    }

    @Test fun `not one byte reaches a server with another certificate`() = good().use { s ->
        val wrong = client(s, "a".repeat(64))
        problem(Problem.OtherCertificate) { wrong.status() }
        problem(Problem.OtherCertificate) { wrong.markSeen(1) }
        s.waitForEnd()
        assertEquals(listOf(2, 2, 0), listOf(s.connections, s.ended, s.bytes).map { it.get() })
    }

    @Test fun `another server on the same port gets nothing`() {
        val s = good()
        val c = client(s)
        runBlocking { c.status() }
        s.close()
        TlsServer(s.address.port) { http(fixture("status.json")) }.use { thief ->
            problem(Problem.OtherCertificate) { c.status() }
            thief.waitForEnd()
            assertEquals(1 to 0, thief.connections.get() to thief.bytes.get())
        }
        problem(Problem.NotReached) { c.status() }
    }

    @Test fun `the fingerprint is read without asking anything`() = good().use { s ->
        assertEquals(s.fingerprint, runBlocking { dial.fingerprint(s.address) })
        s.waitForEnd()
        assertEquals(1 to 0, s.connections.get() to s.bytes.get())
    }

    @Test fun `a redirect is not followed`() = good().use { other ->
        TlsServer { http("", "302 Found", "Location: https://127.0.0.1:${other.address.port}/\r\n") }.use { s ->
            problem(Problem.BadAnswer) { client(s).status() }
            assertEquals(1 to 0, s.connections.get() to other.connections.get())
        }
    }

    @Test fun `answers that are no good`() {
        for ((answer, want) in listOf(
            http("x".repeat(2_000_001)) to Problem.BadAnswer, http("<html>") to Problem.BadAnswer, "SSH-2.0\r\n\r\n" to Problem.BadAnswer,
            http("", "401 No") to Problem.TokenRefused, http("""{"error":{"code":"not_home_network","message":"x"}}""", "403 No") to Problem.NotHomeNetwork,
            http("""{"error":{"code":"internal","message":"The disk list could not be read."}}""", "500 No") to Problem.ServerTrouble("The disk list could not be read."),
        )) TlsServer { answer }.use { s -> problem(want) { client(s).status() }; assertEquals(1, s.connections.get()) }
    }

    @Test fun `a server that hangs is not reached, and is asked once`() = TlsServer { null }.use { s ->
        val start = System.nanoTime()
        problem(Problem.NotReached) { client(s, dial = PinnedDial(500)).status() }
        assertTrue(System.nanoTime() - start < 3_000_000_000)
        assertEquals(1, s.connections.get())
    }

    @Test fun `stopping is not a problem of the server`(): Unit = TlsServer { null }.use { s ->
        runBlocking {
            val asked = async { try { client(s).status(); null } catch (e: Throwable) { e } }
            delay(300)
            asked.cancel()
            assertThrows<CancellationException> { runBlocking { asked.await() } }
            Unit
        }
    }

    /** With an address and a code: look at the certificate first, then prove the code to that one. */
    private fun pairing(proofCode: String) = lateServer { fingerprint, request ->
        val sent = parseObject(request.substringAfter("\r\n\r\n"))
        assertEquals(Proof.app(code, fingerprint, "My phone"), sent.text("proof"))
        http("""{"token":"abc","device_id":"1","server_name":"Home","proof":"${Proof.serverIsRightFor(proofCode, fingerprint)}"}""")
    }
    private fun Proof.serverIsRightFor(code: String, fingerprint: String): String = javax.crypto.Mac.getInstance("HmacSHA256").run {
        init(javax.crypto.spec.SecretKeySpec(code.toByteArray(), "HmacSHA256"))
        doFinal("novrin-home-server-v1|$fingerprint|abc".toByteArray()).joinToString("") { "%02x".format(it) }
    }
    private fun lateServer(answer: (String, String) -> String): TlsServer {
        lateinit var s: TlsServer
        s = TlsServer { answer(s.fingerprint, it) }
        return s
    }

    @Test fun `pairing with an address, and a proof that is wrong gives no token`() {
        pairing(code).use { s ->
            val seen = runBlocking { dial.fingerprint(s.address) }
            assertEquals("abc" to "Home", runBlocking { Client(dial.to(s.address, seen)).pair(code, seen, "My\nphone") }.let { it.token to it.serverName })
        }
        pairing("0000000000").use { s -> problem(Problem.NotProven) { Client(dial.to(s.address, s.fingerprint)).pair(code, s.fingerprint, "My phone") } }
    }
}
