package app.roadlink.core.crypto

import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.interfaces.ECPublicKey
import java.security.spec.ECFieldFp
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

object Hashing {
    fun sha256(vararg parts: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").run {
            parts.forEach(::update)
            digest()
        }

    fun hmac(key: ByteArray, vararg parts: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            parts.forEach(::update)
            doFinal()
        }

    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean = MessageDigest.isEqual(a, b)

    /** RFC 5869 extract-then-expand. */
    fun hkdf(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        require(length in 1..255 * 32)
        val prk = hmac(if (salt.isEmpty()) ByteArray(32) else salt, ikm)
        val out = ByteArray(length)
        var block = ByteArray(0)
        var offset = 0
        var counter = 1
        while (offset < length) {
            block = hmac(prk, block, info, byteArrayOf(counter++.toByte()))
            val n = minOf(block.size, length - offset)
            block.copyInto(out, offset, 0, n)
            offset += n
        }
        return out
    }

    /**
     * PBKDF2-HMAC-SHA256. The secret is hashed to ASCII hex first because providers
     * disagree on how non-ASCII password characters are encoded.
     */
    fun stretch(secret: String, salt: ByteArray, iterations: Int): ByteArray {
        val ascii = sha256(secret.toByteArray(Charsets.UTF_8)).toHex().toCharArray()
        val spec = PBEKeySpec(ascii, salt, iterations, 256)
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }
}

fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

/**
 * ChaCha20-Poly1305 with a 96-bit nonce made of a 32-bit prefix and a 64-bit counter.
 * Each key belongs to one direction (or one sender), so a counter never repeats under a key.
 * Not thread safe.
 */
class Aead(key: ByteArray) {
    private val keySpec = SecretKeySpec(key.copyOf(), "ChaCha20")
    private val encryptor: Cipher = newCipher()
    private val decryptor: Cipher = newCipher()

    fun seal(prefix: Int, counter: Long, aad: ByteArray, aadLen: Int, plaintext: ByteArray): ByteArray {
        encryptor.init(Cipher.ENCRYPT_MODE, keySpec, IvParameterSpec(nonce(prefix, counter)))
        encryptor.updateAAD(aad, 0, aadLen)
        return encryptor.doFinal(plaintext)
    }

    /** Returns null when the packet is not authentic. */
    fun open(
        prefix: Int, counter: Long, aad: ByteArray, aadLen: Int, data: ByteArray, offset: Int, length: Int,
    ): ByteArray? {
        if (length < TAG_SIZE) return null
        return try {
            decryptor.init(Cipher.DECRYPT_MODE, keySpec, IvParameterSpec(nonce(prefix, counter)))
            decryptor.updateAAD(aad, 0, aadLen)
            decryptor.doFinal(data, offset, length)
        } catch (_: GeneralSecurityException) {
            null
        }
    }

    private fun nonce(prefix: Int, counter: Long): ByteArray = ByteArray(12).also { n ->
        for (i in 0 until 4) n[i] = (prefix ushr (24 - 8 * i)).toByte()
        for (i in 0 until 8) n[4 + i] = (counter ushr (56 - 8 * i)).toByte()
    }

    companion object {
        const val TAG_SIZE = 16

        /** The JDK and Conscrypt register the same algorithm under different names. */
        private val algorithm: String by lazy {
            listOf("ChaCha20/Poly1305/NoPadding", "ChaCha20-Poly1305").first { name ->
                runCatching { Cipher.getInstance(name) }.isSuccess
            }
        }

        private fun newCipher(): Cipher = Cipher.getInstance(algorithm)
    }
}

/** Ephemeral ECDH on P-256, the curve every supported Android release ships in its platform provider. */
object Ecdh {
    const val PUBLIC_KEY_SIZE = 65

    private val params: ECParameterSpec by lazy {
        AlgorithmParameters.getInstance("EC").run {
            init(ECGenParameterSpec("secp256r1"))
            getParameterSpec(ECParameterSpec::class.java)
        }
    }

    fun generate(): KeyPair =
        KeyPairGenerator.getInstance("EC").run {
            initialize(ECGenParameterSpec("secp256r1"))
            generateKeyPair()
        }

    fun encode(pair: KeyPair): ByteArray {
        val w = (pair.public as ECPublicKey).w
        return ByteArray(PUBLIC_KEY_SIZE).also { out ->
            out[0] = 4
            w.affineX.writeFixed(out, 1)
            w.affineY.writeFixed(out, 33)
        }
    }

    fun agree(own: KeyPair, peerPublic: ByteArray): ByteArray {
        val point = decodePoint(peerPublic)
        val key = KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(point, params))
        return KeyAgreement.getInstance("ECDH").run {
            init(own.private)
            doPhase(key, true)
            generateSecret()
        }
    }

    private fun decodePoint(raw: ByteArray): ECPoint {
        if (raw.size != PUBLIC_KEY_SIZE || raw[0] != 4.toByte()) throw GeneralSecurityException("Bad point encoding")
        val x = BigInteger(1, raw.copyOfRange(1, 33))
        val y = BigInteger(1, raw.copyOfRange(33, 65))
        val curve = params.curve
        val p = (curve.field as ECFieldFp).p
        // Reject points off the curve: an invalid-curve point would leak bits of the private key.
        if (x >= p || y >= p) throw GeneralSecurityException("Point out of range")
        val rhs = x.modPow(BigInteger.valueOf(3), p).add(curve.a.multiply(x)).add(curve.b).mod(p)
        if (y.multiply(y).mod(p) != rhs) throw GeneralSecurityException("Point not on curve")
        return ECPoint(x, y)
    }

    private fun BigInteger.writeFixed(out: ByteArray, offset: Int) {
        val bytes = toByteArray()
        val start = maxOf(0, bytes.size - 32)
        val len = bytes.size - start
        bytes.copyInto(out, offset + 32 - len, start, bytes.size)
    }
}

/** Sliding-window replay filter (RFC 6479 style) covering the last [SIZE] counters. */
class ReplayWindow {
    private var highest = -1L
    private val bits = LongArray(SIZE / 64)

    /** Call only after the packet authenticated. Returns false for duplicates and packets that are too old. */
    fun accept(counter: Long): Boolean {
        if (counter < 0) return false
        if (counter > highest) {
            val advance = counter - highest
            if (advance >= SIZE) bits.fill(0) else for (c in highest + 1..counter) clear(c)
            highest = counter
            set(counter)
            return true
        }
        if (highest - counter >= SIZE || isSet(counter)) return false
        set(counter)
        return true
    }

    private fun slot(c: Long) = (c % SIZE).toInt()
    private fun set(c: Long) { slot(c).let { bits[it / 64] = bits[it / 64] or (1L shl (it % 64)) } }
    private fun clear(c: Long) { slot(c).let { bits[it / 64] = bits[it / 64] and (1L shl (it % 64)).inv() } }
    private fun isSet(c: Long) = slot(c).let { bits[it / 64] and (1L shl (it % 64)) != 0L }

    private companion object { const val SIZE = 1024 }
}
