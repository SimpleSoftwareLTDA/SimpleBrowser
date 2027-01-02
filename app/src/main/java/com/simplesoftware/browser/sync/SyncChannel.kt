package com.simplesoftware.browser.sync

import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.GeneralSecurityException

/**
 * A failure of the sync: [code] is one of the codes of [SyncChannel] and of the requests
 * (sent to the other side as `{"type":"error","code":...}`).
 */
class SyncException(val code: String, message: String? = null) : IOException(message ?: code)

/**
 * The encrypted channel between a phone (the client) and a TV (the server) over a stream.
 *
 * Messages are JSON objects in frames: the length (4 bytes, big endian) and the bytes. The handshake
 * (protocol 2) starts in the clear: the client sends
 * `{"type":"hello","protocol":2,"nonce":…,"pubkey":…,"pairing":…}` (no pairing when it pairs with the
 * secret of a QR code), where `pubkey` is an ephemeral ECDH P-256 X.509 public key. The server answers
 * with its own nonce and ephemeral public key. Both sides combine the shared key (the pairing key or the
 * secret of the QR code) with the ECDH shared secret and derive the directional keys with HKDF over the
 * full transcript (protocol, pairing id or `"qr"`, both nonces, both public keys), giving new keys and
 * forward secrecy per session. Every later frame is sealed with AES-GCM and the frame counter: a frame
 * of another key, another session or out of its place fails, which also proves key possession.
 *
 * Besides messages, a side can send frames of bytes ([sendBytes]: the chunks of a file), sealed in the
 * same order; the requests tell when they come.
 */
class SyncChannel private constructor(
    private val input: DataInputStream,
    private val output: DataOutputStream,
    sendKey: ByteArray,
    receiveKey: ByteArray,
    private var authenticated: Boolean
) {
    private val sealer = SyncCrypto.SessionCipher(sendKey)
    private val opener = SyncCrypto.SessionCipher(receiveKey)
    private var sendBuf = ByteArray(0)
    private var recvBuf = ByteArray(0)
    private var sent = 0L
    private var received = 0L

    fun send(message: JSONObject) {
        val plain = message.toString().toByteArray(Charsets.UTF_8)
        sendBytes(plain, 0, plain.size)
    }

    /** @throws SyncException [BAD_KEY] if the frame was not sealed with the key of the other side */
    fun receive(): JSONObject {
        return parse(receiveBytes())
    }

    /** A frame of bytes (a chunk of a file), sealed as a message is */
    fun sendBytes(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset) {
        val maxFrameBytes = 4 + length + SyncCrypto.GCM_TAG_BYTES
        val buf = if (maxFrameBytes <= REUSABLE_BUF_MAX) {
            if (sendBuf.size < maxFrameBytes) sendBuf = ByteArray(maxFrameBytes)
            sendBuf
        } else {
            ByteArray(maxFrameBytes)
        }
        val sealedLen = sealer.sealInto(sent++, bytes, offset, length, buf, 4)
        buf[0] = (sealedLen ushr 24).toByte()
        buf[1] = (sealedLen ushr 16).toByte()
        buf[2] = (sealedLen ushr 8).toByte()
        buf[3] = sealedLen.toByte()
        // Coalesce 4-byte length prefix and ciphertext into a single write (1 TCP packet with tcpNoDelay)
        output.write(buf, 0, 4 + sealedLen)
        output.flush()
    }

    /** @throws SyncException [BAD_KEY] if the frame was not sealed with the key of the other side */
    fun receiveBytes(): ByteArray {
        val size = input.readInt()
        val maxSize = if (authenticated) MAX_FRAME else MAX_HANDSHAKE_FRAME
        if (size < 0 || size > maxSize) throw SyncException(BAD_MESSAGE, "frame of $size bytes")
        val plain = if (size <= REUSABLE_BUF_MAX) {
            if (recvBuf.size < size) recvBuf = ByteArray(size)
            input.readFully(recvBuf, 0, size)
            try {
                opener.open(received++, recvBuf, 0, size)
            } catch (e: GeneralSecurityException) {
                throw SyncException(BAD_KEY)
            }
        } else {
            val chunked = readChunked(input, size)
            try {
                opener.open(received++, chunked, 0, size)
            } catch (e: GeneralSecurityException) {
                throw SyncException(BAD_KEY)
            }
        }
        authenticated = true
        return plain
    }

    /** Whether the other side has sent something that was not read yet (an error while this side sends a file) */
    fun hasIncoming(): Boolean = input.available() > 0

    /** What the server got from a client that has a key */
    class Accepted(val channel: SyncChannel, val pairingId: String?)

    companion object {
        const val PROTOCOL = 2
        /** Bookmarks of a big tree fit in it */
        const val MAX_FRAME = 8 * 1024 * 1024
        /** The handshake and the first frame before authentication allow at most 4 KB */
        internal const val MAX_HANDSHAKE_FRAME = 4 * 1024
        /** Max per-direction reusable frame buffer size so large bookmark trees do not stay pinned */
        internal const val REUSABLE_BUF_MAX = 256 * 1024
        /** Chunk size when reading frames larger than [REUSABLE_BUF_MAX] to avoid upfront 8 MB allocation */
        private const val READ_CHUNK_SIZE = 64 * 1024
        /** Linear JSON nesting limit enforced before invoking JSONObject */
        internal const val MAX_JSON_DEPTH = 96

        const val BAD_KEY = "bad_key"
        const val UNKNOWN_PAIRING = "unknown_pairing"
        const val PAIRING_CLOSED = "pairing_closed"
        const val BAD_PROTOCOL = "bad_protocol"
        const val BAD_MESSAGE = "bad_message"

        /**
         * The client side of the handshake.
         * @param pairingId the pairing whose [key] it is, null for the secret of a QR code
         */
        fun connect(input: InputStream, output: OutputStream, key: ByteArray, pairingId: String?): SyncChannel {
            val dataIn = DataInputStream(input)
            val dataOut = DataOutputStream(output)
            val nonce = SyncCrypto.randomBytes(SyncCrypto.NONCE_SIZE)
            val keyPair = SyncCrypto.generateEphemeralKeyPair()
            val clientPubKeyBytes = keyPair.public.encoded
            val hello = JSONObject()
                .put("type", "hello")
                .put("protocol", PROTOCOL)
                .put("nonce", SyncCrypto.encode(nonce))
                .put("pubkey", SyncCrypto.encode(clientPubKeyBytes))
            if (pairingId != null) hello.put("pairing", pairingId)
            writeFrame(dataOut, hello.toString().toByteArray(Charsets.UTF_8))

            val answer = parse(readFrame(dataIn, MAX_HANDSHAKE_FRAME))
            if (answer.optString("type") == "error") throw SyncException(answer.optString("code", BAD_MESSAGE))
            val serverNonce = answer.optString("nonce").let(SyncCrypto::decode)
            if (answer.optString("type") != "hello" || serverNonce == null || serverNonce.size != SyncCrypto.NONCE_SIZE) {
                throw SyncException(BAD_MESSAGE)
            }
            if (answer.optInt("protocol") != PROTOCOL) {
                throw SyncException(BAD_PROTOCOL)
            }
            val serverPubKeyBytes = answer.optString("pubkey").let(SyncCrypto::decode)
                ?: throw SyncException(BAD_MESSAGE)
            val serverPubKey = SyncCrypto.decodePublicKey(serverPubKeyBytes)
                ?: throw SyncException(BAD_MESSAGE)
            val ecdhSecret = try {
                SyncCrypto.ecdhSharedSecret(keyPair.private, serverPubKey)
            } catch (e: GeneralSecurityException) {
                throw SyncException(BAD_MESSAGE)
            }
            val keys = Keys(key, ecdhSecret, pairingId, nonce, serverNonce, clientPubKeyBytes, serverPubKeyBytes)
            return SyncChannel(dataIn, dataOut, sendKey = keys.toServer, receiveKey = keys.toClient, authenticated = true)
        }

        /**
         * The server side of the handshake.
         * @param keyOf the key of a pairing, or of a QR code when the client gives no pairing (null if there
         *   is no such pairing, or no QR code is shown: the client is told [UNKNOWN_PAIRING] or [PAIRING_CLOSED])
         */
        suspend fun accept(input: InputStream, output: OutputStream, keyOf: suspend (pairingId: String?) -> ByteArray?): Accepted {
            val dataIn = DataInputStream(input)
            val dataOut = DataOutputStream(output)
            val hello = parse(readFrame(dataIn, MAX_HANDSHAKE_FRAME))
            val clientNonce = hello.optString("nonce").let(SyncCrypto::decode)
            if (hello.optString("type") != "hello" || clientNonce == null || clientNonce.size != SyncCrypto.NONCE_SIZE) {
                throw SyncException(BAD_MESSAGE)
            }
            if (hello.optInt("protocol") != PROTOCOL) {
                refuse(dataOut, BAD_PROTOCOL)
            }
            val clientPubKeyBytes = hello.optString("pubkey").let(SyncCrypto::decode)
                ?: throw SyncException(BAD_MESSAGE)
            val clientPubKey = SyncCrypto.decodePublicKey(clientPubKeyBytes)
                ?: throw SyncException(BAD_MESSAGE)
            val pairingId = hello.optString("pairing").takeIf { it.isNotEmpty() }
            val key = keyOf(pairingId) ?: refuse(dataOut, if (pairingId == null) PAIRING_CLOSED else UNKNOWN_PAIRING)

            val keyPair = SyncCrypto.generateEphemeralKeyPair()
            val serverPubKeyBytes = keyPair.public.encoded
            val ecdhSecret = try {
                SyncCrypto.ecdhSharedSecret(keyPair.private, clientPubKey)
            } catch (e: GeneralSecurityException) {
                throw SyncException(BAD_MESSAGE)
            }
            val nonce = SyncCrypto.randomBytes(SyncCrypto.NONCE_SIZE)
            val answer = JSONObject()
                .put("type", "hello")
                .put("protocol", PROTOCOL)
                .put("nonce", SyncCrypto.encode(nonce))
                .put("pubkey", SyncCrypto.encode(serverPubKeyBytes))
            writeFrame(dataOut, answer.toString().toByteArray(Charsets.UTF_8))
            val keys = Keys(key, ecdhSecret, pairingId, clientNonce, nonce, clientPubKeyBytes, serverPubKeyBytes)
            return Accepted(
                SyncChannel(dataIn, dataOut, sendKey = keys.toClient, receiveKey = keys.toServer, authenticated = false),
                pairingId
            )
        }

        private fun refuse(output: DataOutputStream, code: String): Nothing {
            writeFrame(output, JSONObject().put("type", "error").put("code", code).toString().toByteArray(Charsets.UTF_8))
            throw SyncException(code)
        }

        private class Keys(
            sharedKey: ByteArray,
            ecdhSecret: ByteArray,
            pairingId: String?,
            clientNonce: ByteArray,
            serverNonce: ByteArray,
            clientPubKey: ByteArray,
            serverPubKey: ByteArray
        ) {
            val toServer: ByteArray
            val toClient: ByteArray

            init {
                val ikm = sharedKey + ecdhSecret
                val salt = clientNonce + serverNonce
                val transcript = ByteArrayOutputStream().apply {
                    DataOutputStream(this).apply {
                        writeInt(PROTOCOL)
                        val idBytes = (pairingId ?: "qr").toByteArray(Charsets.UTF_8)
                        writeInt(idBytes.size)
                        write(idBytes)
                        writeInt(clientNonce.size)
                        write(clientNonce)
                        writeInt(serverNonce.size)
                        write(serverNonce)
                        writeInt(clientPubKey.size)
                        write(clientPubKey)
                        writeInt(serverPubKey.size)
                        write(serverPubKey)
                    }
                }.toByteArray()
                try {
                    toServer = SyncCrypto.hkdf(ikm, salt, transcript + "c2s".toByteArray(Charsets.UTF_8))
                    toClient = SyncCrypto.hkdf(ikm, salt, transcript + "s2c".toByteArray(Charsets.UTF_8))
                } finally {
                    ikm.fill(0)
                    ecdhSecret.fill(0)
                }
            }
        }

        private fun writeFrame(output: DataOutputStream, bytes: ByteArray) {
            output.writeInt(bytes.size)
            output.write(bytes)
            output.flush()
        }

        private fun readFrame(input: DataInputStream, maxSize: Int = MAX_FRAME): ByteArray {
            val size = input.readInt()
            if (size < 0 || size > maxSize) throw SyncException(BAD_MESSAGE, "frame of $size bytes")
            return if (size <= REUSABLE_BUF_MAX) {
                ByteArray(size).also { input.readFully(it) }
            } else {
                readChunked(input, size)
            }
        }

        private fun readChunked(input: DataInputStream, totalSize: Int): ByteArray {
            var out = ByteArray(minOf(totalSize, READ_CHUNK_SIZE))
            var offset = 0
            while (offset < totalSize) {
                val toRead = minOf(READ_CHUNK_SIZE, totalSize - offset)
                if (offset + toRead > out.size) {
                    val newSize = minOf(totalSize, maxOf(out.size * 2, offset + toRead))
                    out = out.copyOf(newSize)
                }
                input.readFully(out, offset, toRead)
                offset += toRead
            }
            return out
        }

        internal fun checkJsonDepth(text: String, maxDepth: Int = MAX_JSON_DEPTH) {
            var depth = 0
            var inString = false
            var escaped = false
            for (c in text) {
                if (inString) {
                    when {
                        escaped -> escaped = false
                        c == '\\' -> escaped = true
                        c == '"' -> inString = false
                    }
                } else {
                    when (c) {
                        '"' -> inString = true
                        '{', '[' -> {
                            depth++
                            if (depth > maxDepth) throw SyncException(BAD_MESSAGE, "json nesting too deep")
                        }
                        '}', ']' -> {
                            depth--
                            if (depth < 0) throw SyncException(BAD_MESSAGE, "unexpected json closing token")
                        }
                    }
                }
            }
        }

        internal fun parse(bytes: ByteArray): JSONObject {
            val text = String(bytes, Charsets.UTF_8)
            checkJsonDepth(text, MAX_JSON_DEPTH)
            return try {
                JSONObject(text)
            } catch (e: JSONException) {
                throw SyncException(BAD_MESSAGE)
            }
        }
    }
}
