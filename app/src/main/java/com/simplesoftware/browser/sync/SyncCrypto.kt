package com.simplesoftware.browser.sync

import android.util.Base64
import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECFieldFp
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The primitives of the sync channel: random bytes, ephemeral ECDH P-256, HKDF-SHA256 (RFC 5869)
 * and AES-256-GCM.
 */
object SyncCrypto {
    const val KEY_SIZE = 32
    const val NONCE_SIZE = 16
    const val GCM_TAG_BITS = 128
    const val GCM_TAG_BYTES = GCM_TAG_BITS / 8
    const val ECDH_CURVE = "secp256r1"
    private const val GCM_IV_SIZE = 12
    /** X.509 SubjectPublicKeyInfo for P-256 is 91 bytes uncompressed (59 compressed) */
    private const val MAX_PUBLIC_KEY_BYTES = 256

    private val random = SecureRandom()

    private val p256Spec: ECParameterSpec by lazy {
        AlgorithmParameters.getInstance("EC").run {
            init(ECGenParameterSpec(ECDH_CURVE))
            getParameterSpec(ECParameterSpec::class.java)
        }
    }

    fun randomBytes(size: Int): ByteArray = ByteArray(size).also { random.nextBytes(it) }

    /** A random id that is safe in urls and file names */
    fun randomId(): String = encode(randomBytes(16))

    fun encode(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

    /** @return null if the text is not base64url */
    fun decode(text: String): ByteArray? = try {
        Base64.decode(text, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    } catch (e: IllegalArgumentException) {
        null
    }

    fun generateEphemeralKeyPair(): KeyPair =
        KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec(ECDH_CURVE), random)
        }.generateKeyPair()

    /**
     * Decodes and validates an X.509-encoded P-256 public key.
     * @return null if the encoding is invalid, uses another curve, or the point is not on P-256
     */
    fun decodePublicKey(bytes: ByteArray): ECPublicKey? {
        if (bytes.isEmpty() || bytes.size > MAX_PUBLIC_KEY_BYTES) return null
        val key = try {
            KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(bytes)) as? ECPublicKey
        } catch (e: GeneralSecurityException) {
            null
        } ?: return null
        return key.takeIf(::isValidP256PublicKey)
    }

    /** Computes the ECDH shared secret; caller must validate [peerPublicKey] with [decodePublicKey] first */
    fun ecdhSharedSecret(privateKey: PrivateKey, peerPublicKey: ECPublicKey): ByteArray {
        val secret = KeyAgreement.getInstance("ECDH").run {
            init(privateKey)
            doPhase(peerPublicKey, true)
            generateSecret()
        }
        if (secret.isEmpty() || secret.all { it == 0.toByte() }) {
            throw GeneralSecurityException("invalid ECDH shared secret")
        }
        return secret
    }

    private fun isValidP256PublicKey(key: ECPublicKey): Boolean {
        val params = key.params ?: return false
        val curve = params.curve ?: return false
        val expectedCurve = p256Spec.curve
        if (curve.field != expectedCurve.field ||
            curve.a != expectedCurve.a ||
            curve.b != expectedCurve.b ||
            params.generator != p256Spec.generator ||
            params.order != p256Spec.order ||
            params.cofactor != p256Spec.cofactor
        ) {
            return false
        }
        val point = key.w ?: return false
        if (point == ECPoint.POINT_INFINITY) return false
        val field = curve.field as? ECFieldFp ?: return false
        val p = field.p
        val x = point.affineX
        val y = point.affineY
        if (x.signum() < 0 || x >= p || y.signum() < 0 || y >= p) return false
        val lhs = y.modPow(BigInteger.valueOf(2), p)
        val rhs = x.modPow(BigInteger.valueOf(3), p)
            .add(curve.a.multiply(x))
            .add(curve.b)
            .mod(p)
        return lhs == rhs
    }

    fun hmac(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    /** HKDF-SHA256 of [length] bytes (at most 32: one block of the expand step is enough here) */
    fun hkdf(secret: ByteArray, salt: ByteArray, info: String, length: Int = KEY_SIZE): ByteArray =
        hkdf(secret, salt, info.toByteArray(Charsets.UTF_8), length)

    /** HKDF-SHA256 of [length] bytes (at most 32: one block of the expand step is enough here) */
    fun hkdf(secret: ByteArray, salt: ByteArray, info: ByteArray, length: Int = KEY_SIZE): ByteArray {
        require(length <= 32)
        val prk = hmac(salt, secret)
        return hmac(prk, info + byteArrayOf(1)).copyOf(length)
    }

    /**
     * AES-GCM with the [counter] as the IV: each key encrypts its messages in order, the counter
     * of a message is never used twice with the same key
     */
    fun seal(key: ByteArray, counter: Long, plain: ByteArray, offset: Int = 0, length: Int = plain.size - offset): ByteArray =
        cipher(Cipher.ENCRYPT_MODE, key, counter).doFinal(plain, offset, length)

    /** @throws javax.crypto.AEADBadTagException if the data was not sealed with this key and counter */
    fun open(key: ByteArray, counter: Long, sealed: ByteArray): ByteArray =
        cipher(Cipher.DECRYPT_MODE, key, counter).doFinal(sealed)

    private fun cipher(mode: Int, key: ByteArray, counter: Long): Cipher {
        val iv = ByteArray(GCM_IV_SIZE)
        writeCounterIv(iv, counter)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        return cipher
    }

    private fun writeCounterIv(iv: ByteArray, counter: Long) {
        for (i in 0 until 8) {
            iv[GCM_IV_SIZE - 1 - i] = (counter ushr (8 * i)).toByte()
        }
    }

    /**
     * Reusable per-direction AES-256-GCM cipher state (avoids allocating [Cipher], [SecretKeySpec],
     * and IV array for every frame). Not thread-safe.
     */
    internal class SessionCipher(key: ByteArray) {
        private val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        private val secretKey = SecretKeySpec(key, "AES")
        private val iv = ByteArray(GCM_IV_SIZE)

        /**
         * Encrypts `plain[offset until offset + length]` directly into `out[outOffset..]`.
         * Caller must ensure `out.size - outOffset >= length + GCM_TAG_BYTES`.
         * @return the number of bytes written (ciphertext + GCM tag)
         */
        fun sealInto(counter: Long, plain: ByteArray, offset: Int, length: Int, out: ByteArray, outOffset: Int): Int {
            writeCounterIv(iv, counter)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            return cipher.doFinal(plain, offset, length, out, outOffset)
        }

        /** @throws javax.crypto.AEADBadTagException if the data was not sealed with this key and counter */
        fun open(counter: Long, sealed: ByteArray, offset: Int = 0, length: Int = sealed.size - offset): ByteArray {
            writeCounterIv(iv, counter)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            return cipher.doFinal(sealed, offset, length)
        }
    }
}
