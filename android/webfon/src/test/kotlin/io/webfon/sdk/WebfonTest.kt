package io.webfon.sdk

import okio.ByteString.Companion.decodeBase64
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.ECPublicKey

class IdentityTest {
    // A P-256 public key and what the widget's dpop.js computes for it (its own thumbprint and uidFromJkt, run in Node).
    private val jwk = mapOf(
        "crv" to "P-256", "kty" to "EC",
        "x" to "8jgs8zdvZ47-Pi_TOSkenUBpzQkL36x9nKihG6hWqbk", "y" to "kXW5ix4BFFB4cI2vO_zxH6DKfKzV4kNj8Q6T0hb3c_U",
    )

    @Test
    fun thumbprintAndUidMatchDpopJs() {
        val jkt = Identity.thumbprint(jwk)
        assertEquals("NmNj9MqKFheDZfpdfK5XVHA_UosCzRwuSrFzUd4dZ2U", jkt)
        assertEquals("92580a41-33f2-49bc-985c-c705d06831cc", Identity.uidFromJkt(jkt))
    }

    @Test
    fun jwkOfAKeyRoundTrips() = repeat(300) {   // now and then a coordinate starts with a zero byte
        val key = key().public as ECPublicKey
        val jwk = Identity.jwk(key)
        for ((name, coordinate) in listOf("x" to key.w.affineX, "y" to key.w.affineY)) {
            val bytes = bytes(jwk.getValue(name))
            assertEquals(32, bytes.size)
            assertEquals(coordinate, BigInteger(1, bytes))
        }
    }

    @Test
    fun proofIsAnEs256JwsBoundToTheToken() {
        val key = key()
        val parts = Identity.proof("abc", iat = 1_700_000_000, key = key).split(".")
        assertEquals(3, parts.size)

        val header = JSONObject(bytes(parts[0]).decodeToString())
        assertEquals("dpop+jwt", header["typ"])
        assertEquals("ES256", header["alg"])
        val jwk = header.getJSONObject("jwk")
        assertEquals(Identity.jwk(key.public as ECPublicKey), jwk.keys().asSequence().associateWith(jwk::getString))
        val payload = JSONObject(bytes(parts[1]).decodeToString())
        assertEquals(1_700_000_000, payload["iat"])
        assertEquals("ungWv48Bz-pBQUDeXa4iI7ADYaOWF3qctBD_YfIAFa0", payload["ath"])   // dpop.js b64u(sha256('abc'))
        assertEquals(setOf("iat", "ath"), payload.keys().asSequence().toSet())
        assertTrue(verifies(key, parts[0] + "." + parts[1], bytes(parts[2])))
    }

    @Test
    fun signatureIsRawRS() = repeat(300) {   // now and then r or s is shorter than 32 bytes
        val key = key()
        val signature = bytes(Identity.sign("a.b", key))
        assertEquals(64, signature.size)
        assertTrue(verifies(key, "a.b", signature))
    }

    @Test
    fun claims() {
        val token = "e30." + Identity.b64url("""{"type":"user","exp":1700000000}""".toByteArray()) + ".sig"
        assertEquals("user", Identity.claims(token)?.get("type"))
        assertNull(Identity.claims("not-a-jwt"))
        assertNull(Identity.claims("a.b.c"))
        assertTrue(!Identity.usable(token))
        assertTrue(Identity.usable("e30.e30.sig"))   // no exp
    }

    private fun key(): KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()

    private fun bytes(b64url: String) = b64url.decodeBase64()!!.toByteArray()

    /** Back to DER, as Java verifies. */
    private fun verifies(key: KeyPair, input: String, raw: ByteArray): Boolean {
        val numbers = listOf(raw.copyOf(32), raw.copyOfRange(32, 64)).map { BigInteger(1, it).toByteArray() }
        val body = numbers.map { byteArrayOf(2, it.size.toByte()) + it }.reduce(ByteArray::plus)
        val der = byteArrayOf(0x30, body.size.toByte()) + body
        return Signature.getInstance("SHA256withECDSA").run {
            initVerify(key.public)
            update(input.toByteArray())
            verify(der)
        }
    }
}

class SocketTest {
    @Test
    fun url() {
        val expected = "wss://socket.webfon.dev/ws?token=a.b-c_d&dpop=e.f.g&app=android"
        for (uri in listOf("socket.webfon.dev/ws", "https://socket.webfon.dev/ws", "WSS://socket.webfon.dev/ws"))
            assertEquals(expected, Socket.url(uri, "a.b-c_d", "e.f.g"))
        assertEquals("wss://socket.webfon.dev/ws?token=a%2Bb%3D&dpop=x&app=android", Socket.url("socket.webfon.dev/ws", "a+b=", "x"))
    }

    @Test
    fun backoffBounds() {
        var delay = Socket.FIRST_DELAY
        for (expected in listOf(3_000L, 6_000, 12_000, 24_000, 30_000, 30_000)) {
            assertEquals(expected, delay)
            repeat(200) {
                val (wait, next) = Socket.backoff(delay)
                assertTrue(wait in delay / 2..delay)
                assertEquals(minOf(delay * 2, 30_000), next)
            }
            delay = Socket.backoff(delay).second
        }
    }

    @Test
    fun jsonNullIsNoText() {
        assertNull(JSONObject("""{"token":null}""").text("token"))
        assertNull(JSONObject("{}").text("token"))
        assertEquals("a", JSONObject("""{"token":"a"}""").text("token"))
    }
}

class RingTextsTest {
    @Test
    fun texts() {
        assertEquals("Reddet", RingTexts.of("tr-TR")[2])
        assertEquals(RingTexts.of("en-US"), RingTexts.of("xx"))
        assertTrue(RingTexts.all.values.all { it.size == 3 })
    }
}
