package app.roadlink.core.mesh

import app.roadlink.core.crypto.Aead
import app.roadlink.core.crypto.Hashing
import app.roadlink.core.crypto.ReplayWindow
import app.roadlink.core.wire.Hello
import app.roadlink.core.wire.HelloAck
import app.roadlink.core.wire.PeerId
import app.roadlink.core.wire.Wire
import java.nio.ByteBuffer

/** An authenticated pairwise channel with separate keys per direction. */
internal class Session private constructor(
    val id: Int, private val sendKey: Aead, private val receiveKey: Aead, val createdAt: Long,
) {
    /** The responder must not trust the session until the initiator proves it holds the ephemeral key. */
    var confirmed = false
    private var counter = 0L
    private val replay = ReplayWindow()

    fun seal(self: PeerId, plaintext: ByteArray): ByteArray {
        val n = counter++
        val header = Wire.buffer(12, Wire.CONTROL, self).putInt(id).putLong(n).array()
        return header + sendKey.seal(id, n, header, header.size, plaintext)
    }

    fun open(raw: ByteArray): ByteArray? {
        val head = Wire.HEADER + 12
        if (raw.size < head) return null
        val n = ByteBuffer.wrap(raw, Wire.HEADER + 4, 8).long
        val plain = receiveKey.open(id, n, raw, head, raw, head, raw.size - head) ?: return null
        return plain.takeIf { replay.accept(n) }
    }

    companion object {
        fun idOf(raw: ByteArray): Int? =
            if (raw.size < Wire.HEADER + 12) null else ByteBuffer.wrap(raw, Wire.HEADER, 4).int

        fun derive(shared: ByteArray, psk: ByteArray, hello: Hello, ack: HelloAck, initiator: Boolean, now: Long): Session {
            val transcript = Hashing.sha256(hello.raw, ack.raw)
            val okm = Hashing.hkdf(shared, psk, "ROADLINK/1 session".toByteArray() + transcript, 68)
            val toResponder = Aead(okm.copyOfRange(0, 32))
            val toInitiator = Aead(okm.copyOfRange(32, 64))
            return Session(
                ByteBuffer.wrap(okm, 64, 4).int,
                if (initiator) toResponder else toInitiator,
                if (initiator) toInitiator else toResponder,
                now,
            )
        }
    }
}
