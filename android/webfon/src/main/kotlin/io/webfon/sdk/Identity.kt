package io.webfon.sdk

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.encodeUtf8
import okio.ByteString.Companion.toByteString
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The visitor's DPoP key and what the widget's dpop.js derives from it: the JWK, its RFC 7638 thumbprint (jkt), the uid,
 * the handshake proof. The private key never leaves the device: the widget asks the bridge to sign. Its first use makes or
 * opens the key, which takes the Keystore a while: off the main thread.
 */
internal object Identity {
    private val key by lazy(::loadKey)
    val jwk by lazy { jwk(key.public as ECPublicKey) }
    val jkt by lazy { thumbprint(jwk) }
    val uid by lazy { uidFromJkt(jkt) }

    fun b64url(data: ByteArray) = data.toByteString().base64Url().trimEnd('=')

    fun sha256(text: String) = text.encodeUtf8().sha256().toByteArray()

    fun jwk(key: ECPublicKey) = mapOf("crv" to "P-256", "kty" to "EC", "x" to b64url(fixed(key.w.affineX)), "y" to b64url(fixed(key.w.affineY)))

    /** dpop.js `thumbprint`: SHA-256 over the canonical member set. */
    fun thumbprint(jwk: Map<String, String>) =
        b64url(sha256("""{"crv":"${jwk["crv"]}","kty":"${jwk["kty"]}","x":"${jwk["x"]}","y":"${jwk["y"]}"}"""))

    /** dpop.js `uidFromJkt` (and the socket's Go derivation): the first 16 bytes of sha256(jkt), shaped as a UUID v4. */
    fun uidFromJkt(jkt: String): String {
        val b = sha256(jkt)
        b[6] = (b[6].toInt() and 0x0f or 0x40).toByte()
        b[8] = (b[8].toInt() and 0x3f or 0x80).toByte()
        return ByteBuffer.wrap(b).let { UUID(it.getLong(), it.getLong()) }.toString()
    }

    /** base64url ES256 signature (raw r||s, 64 bytes) of `input`'s UTF-8: the bridge's `sign`. */
    fun sign(input: String, key: KeyPair = this.key): String {
        val der = Signature.getInstance("SHA256withECDSA").run {
            initSign(key.private)
            update(input.toByteArray())
            sign()
        }
        return b64url(raw(der))
    }

    /** dpop.js `createProof`: a compact JWS bound to the socket token, new for every handshake. */
    fun proof(token: String, iat: Long = System.currentTimeMillis() / 1000, key: KeyPair = this.key): String {
        val jwk = jwk(key.public as ECPublicKey)
        val header = """{"typ":"dpop+jwt","alg":"ES256","jwk":{"crv":"P-256","kty":"EC","x":"${jwk["x"]}","y":"${jwk["y"]}"}}"""
        val payload = """{"iat":$iat,"ath":"${b64url(sha256(token))}"}"""
        val input = b64url(header.toByteArray()) + "." + b64url(payload.toByteArray())
        return input + "." + sign(input, key)
    }

    /** Java's signature, DER's SEQUENCE(INTEGER r, INTEGER s), as the raw 64-byte r||s JWS wants. */
    fun raw(der: ByteArray): ByteArray {
        var at = 2   // a P-256 signature is under 128 bytes: the sequence's length takes one
        fun next(): ByteArray {
            val from = at + 2
            at = from + der[at + 1]
            return fixed(BigInteger(der.copyOfRange(from, at)))
        }
        return next() + next()
    }

    /** A positive number in 32 bytes: without the sign byte Java puts first, or with the zeros it leaves out. */
    private fun fixed(number: BigInteger): ByteArray {
        val bytes = number.toByteArray()
        return ByteArray(32).also { bytes.copyInto(it, maxOf(0, 32 - bytes.size), maxOf(0, bytes.size - 32)) }
    }

    /** A token's claims, unverified: the API and the socket verify it. */
    fun claims(token: String): JSONObject? {
        val parts = token.split(".")
        val json = if (parts.size == 3) parts[1].decodeBase64()?.utf8() else null
        return try { json?.let(::JSONObject) } catch (e: JSONException) { null }
    }

    /** Not past its exp, 30 s of skew aside (a token without one never expires here). */
    fun usable(token: String): Boolean {
        val exp = claims(token)?.optDouble("exp") ?: return true
        return exp.isNaN() || exp > System.currentTimeMillis() / 1000 + 30
    }

    /**
     * The Keystore's key, made on the first run: nothing reads it out, no backup takes it along. On a phone whose Keystore
     * fails, one for this run alone: a visitor with a new identity each time, in an app that goes on.
     */
    private fun loadKey(): KeyPair = try {
        val alias = "webfon-dpop"
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        val private = store.getKey(alias, null) as? PrivateKey
        if (private != null) KeyPair(store.getCertificate(alias).publicKey, private)
        else KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, KEYSTORE).run {
            initialize(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .build()
            )
            generateKeyPair()
        }
    } catch (e: Exception) {
        KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
    }
}

/** A sign-in made in the widget, on this device alone: under a Keystore key, out of the app's backups. */
internal object Vault {
    private const val CIPHER = "AES/GCM/NoPadding"
    private const val IV = 12

    /** null: nothing kept, or nothing this device can open any more. */
    fun read(name: String): String? = try {
        val bytes = file(name).takeIf(File::exists)?.readBytes()
        bytes?.let {
            val cipher = Cipher.getInstance(CIPHER).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, it, 0, IV)) }
            cipher.doFinal(it, IV, it.size - IV).decodeToString()
        }
    } catch (e: Exception) { null }

    /** Replaces it; null deletes it. */
    fun write(name: String, text: String?) {
        try {
            if (text == null) { file(name).delete(); return }
            val cipher = Cipher.getInstance(CIPHER).apply { init(Cipher.ENCRYPT_MODE, key()) }
            file(name).writeBytes(cipher.iv + cipher.doFinal(text.toByteArray()))
        } catch (e: Exception) { /* the member signs in again at the next run */ }
    }

    private fun file(name: String) = File(Screens.app.noBackupFilesDir, "webfon-$name")

    private fun key(): SecretKey {
        val alias = "webfon-vault"
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        return store.getKey(alias, null) as? SecretKey ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).run {
            init(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build()
            )
            generateKey()
        }
    }
}

private const val KEYSTORE = "AndroidKeyStore"
