package app.roadlink.core.wire

import app.roadlink.core.crypto.Aead
import app.roadlink.core.crypto.Ecdh
import app.roadlink.core.crypto.Hashing
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer

/** Random per-process identity. It is not tied to hardware and changes on every launch. */
@JvmInline
value class PeerId(val value: Long) : Comparable<PeerId> {
    override fun compareTo(other: PeerId) = value.compareTo(other.value)
    override fun toString() = "%016x".format(value)
}

/**
 * Datagram layout. Every packet starts with a 12-byte header:
 * `'R' 'L' (version<<4 | type) flags senderId(8)`.
 */
object Wire {
    const val VERSION = 1
    const val HEADER = 12
    const val MAX_PACKET = 1400
    const val MAC = 16

    const val HELLO = 1
    const val HELLO_ACK = 2
    const val CONTROL = 3
    const val VOICE = 4
    const val RELAY = 5
    const val BEACON = 6
    const val REJECT = 7

    const val FLAG_FORWARDED = 1

    class Header(val type: Int, val flags: Int, val sender: PeerId)

    fun readHeader(b: ByteArray): Header? {
        if (b.size < HEADER || b.size > MAX_PACKET || b[0] != 'R'.code.toByte() || b[1] != 'L'.code.toByte()) return null
        val vt = b[2].toInt() and 0xff
        if (vt ushr 4 != VERSION) return null
        return Header(vt and 0xf, b[3].toInt() and 0xff, PeerId(ByteBuffer.wrap(b, 4, 8).long))
    }

    fun buffer(size: Int, type: Int, sender: PeerId, flags: Int = 0): ByteBuffer =
        ByteBuffer.allocate(HEADER + size)
            .put('R'.code.toByte()).put('L'.code.toByte())
            .put((VERSION shl 4 or type).toByte()).put(flags.toByte())
            .putLong(sender.value)

    fun mac(key: ByteArray, size: Int, vararg parts: ByteArray): ByteArray = Hashing.hmac(key, *parts).copyOf(size)

    inline fun <T> parse(block: () -> T): T? = try {
        block()
    } catch (_: BufferUnderflowException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: IndexOutOfBoundsException) {
        null
    }

    fun ByteBuffer.bytes(n: Int): ByteArray {
        if (n < 0 || n > remaining()) throw BufferUnderflowException()
        return ByteArray(n).also { get(it) }
    }

    fun ByteBuffer.putText(s: String, max: Int): ByteBuffer {
        val b = truncateUtf8(s, max)
        return put(b.size.toByte()).put(b)
    }

    fun ByteBuffer.text(): String = String(bytes(get().toInt() and 0xff), Charsets.UTF_8).filter { !it.isISOControl() }

    private fun truncateUtf8(s: String, max: Int): ByteArray {
        var t = s
        while (true) {
            val b = t.toByteArray(Charsets.UTF_8)
            if (b.size <= max) return b
            t = t.dropLast(if (t.length > 1 && t[t.length - 1].isLowSurrogate()) 2 else 1)
        }
    }
}

/** First handshake message: proves knowledge of the channel PSK and offers an ephemeral key. */
class Hello(val sender: PeerId, val tag: ByteArray, val nonce: ByteArray, val publicKey: ByteArray, val raw: ByteArray) {
    fun authentic(psk: ByteArray): Boolean = raw.size == SIZE && Hashing.constantTimeEquals(
        raw.copyOfRange(SIZE - Wire.MAC, SIZE),
        Wire.mac(psk, Wire.MAC, LABEL, raw.copyOf(SIZE - Wire.MAC)),
    )

    companion object {
        const val NONCE = 16
        private const val BODY = 8 + NONCE + Ecdh.PUBLIC_KEY_SIZE
        const val SIZE = Wire.HEADER + BODY + Wire.MAC
        private val LABEL = "hello".toByteArray()

        fun create(sender: PeerId, tag: ByteArray, nonce: ByteArray, publicKey: ByteArray, psk: ByteArray): Hello {
            val body = Wire.buffer(BODY, Wire.HELLO, sender).put(tag).put(nonce).put(publicKey).array()
            return Hello(sender, tag, nonce, publicKey, body + Wire.mac(psk, Wire.MAC, LABEL, body))
        }

        fun parse(raw: ByteArray, sender: PeerId): Hello? {
            if (raw.size != SIZE) return null
            val b = ByteBuffer.wrap(raw, Wire.HEADER, BODY)
            return with(Wire) { Hello(sender, b.bytes(8), b.bytes(NONCE), b.bytes(Ecdh.PUBLIC_KEY_SIZE), raw) }
        }
    }
}

class HelloAck(val sender: PeerId, val helloNonce: ByteArray, val publicKey: ByteArray, val raw: ByteArray) {
    /** The MAC covers the hello it answers, which binds both ephemeral keys to one exchange. */
    fun authentic(psk: ByteArray, hello: ByteArray): Boolean = Hashing.constantTimeEquals(
        raw.copyOfRange(SIZE - Wire.MAC, SIZE),
        Wire.mac(psk, Wire.MAC, LABEL, hello, raw.copyOf(SIZE - Wire.MAC)),
    )

    companion object {
        private const val BODY = Hello.NONCE + Ecdh.PUBLIC_KEY_SIZE
        const val SIZE = Wire.HEADER + BODY + Wire.MAC
        private val LABEL = "hello-ack".toByteArray()

        fun create(sender: PeerId, hello: Hello, publicKey: ByteArray, psk: ByteArray): HelloAck {
            val body = Wire.buffer(BODY, Wire.HELLO_ACK, sender).put(hello.nonce).put(publicKey).array()
            return HelloAck(sender, hello.nonce, publicKey, body + Wire.mac(psk, Wire.MAC, LABEL, hello.raw, body))
        }

        fun parse(raw: ByteArray, sender: PeerId): HelloAck? {
            if (raw.size != SIZE) return null
            val b = ByteBuffer.wrap(raw, Wire.HEADER, BODY)
            return with(Wire) { HelloAck(sender, b.bytes(Hello.NONCE), b.bytes(Ecdh.PUBLIC_KEY_SIZE), raw) }
        }
    }
}

enum class RejectReason { ROOM_FULL, BAD_PASSWORD }

/**
 * Answer to a hello that cannot be accepted. A BAD_PASSWORD reject cannot be authenticated
 * (the keys differ by definition), so receivers only ever use it to word an error message.
 */
class Reject(val helloNonce: ByteArray, val reason: RejectReason) {
    fun encode(sender: PeerId): ByteArray =
        Wire.buffer(Hello.NONCE + 1, Wire.REJECT, sender).put(helloNonce).put(reason.ordinal.toByte()).array()

    companion object {
        fun parse(raw: ByteArray): Reject? = Wire.parse {
            val b = ByteBuffer.wrap(raw, Wire.HEADER, raw.size - Wire.HEADER)
            with(Wire) { Reject(b.bytes(Hello.NONCE), RejectReason.entries[b.get().toInt().coerceIn(0, 1)]) }
        }
    }
}

/** Presence announcement, sent as a local broadcast and mirrored in the NSD TXT record. */
class Beacon(val sender: PeerId, val tag: ByteArray, val port: Int, val name: String, val mac: ByteArray, private val body: ByteArray) {
    fun authentic(discoveryKey: ByteArray) =
        Hashing.constantTimeEquals(mac, Wire.mac(discoveryKey, Wire.MAC, LABEL, body))

    fun encode(): ByteArray = body + mac

    companion object {
        const val MAX_NAME_BYTES = 48
        private val LABEL = "beacon".toByteArray()

        fun create(sender: PeerId, tag: ByteArray, port: Int, name: String, discoveryKey: ByteArray): Beacon {
            val b = Wire.buffer(8 + 2 + 1 + MAX_NAME_BYTES, Wire.BEACON, sender).put(tag).putShort(port.toShort())
            with(Wire) { b.putText(name, MAX_NAME_BYTES) }
            val body = b.array().copyOf(b.position())
            return Beacon(sender, tag, port, name, Wire.mac(discoveryKey, Wire.MAC, LABEL, body), body)
        }

        fun parse(raw: ByteArray, sender: PeerId): Beacon? = Wire.parse {
            if (raw.size < Wire.HEADER + 11 + Wire.MAC) return null
            val split = raw.size - Wire.MAC
            val b = ByteBuffer.wrap(raw, Wire.HEADER, split - Wire.HEADER)
            with(Wire) {
                Beacon(sender, b.bytes(8), b.short.toInt() and 0xffff, b.text(), raw.copyOfRange(split, raw.size), raw.copyOf(split))
            }
        }
    }
}

/**
 * Carries a finished packet through a member that can reach both ends. The relay sees only
 * ciphertext. One hop only: a forwarded packet is never forwarded again.
 */
class Relay(val origin: PeerId, val forwarded: Boolean, val destinations: List<PeerId>, val inner: ByteArray) {
    fun encode(relayKey: ByteArray): ByteArray {
        val b = Wire.buffer(1 + destinations.size * 8 + inner.size, Wire.RELAY, origin, if (forwarded) Wire.FLAG_FORWARDED else 0)
        b.put(destinations.size.toByte())
        destinations.forEach { b.putLong(it.value) }
        val body = b.put(inner).array()
        return body + Wire.mac(relayKey, MAC, LABEL, body)
    }

    companion object {
        private const val MAC = 8
        private const val MAX_DESTINATIONS = 32
        private val LABEL = "relay".toByteArray()

        fun parse(raw: ByteArray, header: Wire.Header, relayKey: ByteArray): Relay? = Wire.parse {
            val split = raw.size - MAC
            if (split <= Wire.HEADER) return null
            val body = raw.copyOf(split)
            if (!Hashing.constantTimeEquals(raw.copyOfRange(split, raw.size), Wire.mac(relayKey, MAC, LABEL, body))) return null
            val b = ByteBuffer.wrap(body, Wire.HEADER, split - Wire.HEADER)
            val n = b.get().toInt()
            if (n !in 1..MAX_DESTINATIONS) return null
            val dst = List(n) { PeerId(b.long) }
            with(Wire) { Relay(header.sender, header.flags and FLAG_FORWARDED != 0, dst, b.bytes(b.remaining())) }
        }
    }
}

class VoiceFrame(val turn: Int, val seq: Long, val last: Boolean, val payload: ByteArray)

/** Encrypts outgoing voice once per frame, whatever the number of listeners. */
class VoiceSealer(private val self: PeerId, val epoch: Int, val key: ByteArray) {
    private val aead = Aead(key)
    var nextSeq = 0L
        private set

    fun seal(turn: Int, last: Boolean, payload: ByteArray): ByteArray {
        val seq = nextSeq++
        check(seq < 0xffff_ffffL) { "Voice key exhausted" }
        val header = Wire.buffer(8, Wire.VOICE, self).putInt(epoch).putInt(seq.toInt()).array()
        val plain = ByteBuffer.allocate(5 + payload.size).putInt(turn).put(if (last) 1 else 0).put(payload).array()
        return header + aead.seal(epoch, seq, header, header.size, plain)
    }
}

class VoiceOpener(val epoch: Int, key: ByteArray) {
    private val aead = Aead(key)

    fun open(raw: ByteArray): VoiceFrame? = Wire.parse {
        val head = Wire.HEADER + 8
        if (raw.size < head + 5 + Aead.TAG_SIZE) return null
        val seq = ByteBuffer.wrap(raw, Wire.HEADER + 4, 4).int.toLong() and 0xffff_ffffL
        val plain = aead.open(epoch, seq, raw, head, raw, head, raw.size - head) ?: return null
        val b = ByteBuffer.wrap(plain)
        VoiceFrame(b.int, seq, b.get().toInt() and 1 != 0, plain.copyOfRange(5, plain.size))
    }

    companion object {
        fun epochOf(raw: ByteArray): Int? =
            if (raw.size < Wire.HEADER + 8) null else ByteBuffer.wrap(raw, Wire.HEADER, 4).int
    }
}
