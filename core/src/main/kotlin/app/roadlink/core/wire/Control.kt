package app.roadlink.core.wire

import app.roadlink.core.wire.Wire.bytes
import app.roadlink.core.wire.Wire.putText
import app.roadlink.core.wire.Wire.text
import java.nio.ByteBuffer

/** Messages exchanged inside an authenticated pairwise session. */
sealed interface Control {
    data class Ping(val sentAt: Long) : Control
    data class Pong(val sentAt: Long) : Control
    data class Ack(val messageId: Int) : Control
    data class Profile(val name: String) : Control
    class SenderKey(val epoch: Int, val key: ByteArray) : Control
    data class Roster(val members: List<Member>) : Control
    data class FloorTake(val turn: Int) : Control
    data class FloorRelease(val turn: Int) : Control
    data class ReceiverReport(val lossPercent: Int, val jitterMs: Int) : Control
    data object Bye : Control

    /** [address] is an IPv4/IPv6 address in network order, or null when only a relay can reach the member. */
    class Member(val id: PeerId, val address: ByteArray?, val port: Int) {
        override fun equals(other: Any?) =
            other is Member && id == other.id && port == other.port && address.contentEquals(other.address)
        override fun hashCode() = id.hashCode()
    }

    companion object {
        private const val MAX_ROSTER = 32

        fun encode(messageId: Int, m: Control): ByteArray {
            val b = ByteBuffer.allocate(Wire.MAX_PACKET)
            b.putShort(messageId.toShort())
            when (m) {
                is Ping -> b.put(1).putLong(m.sentAt)
                is Pong -> b.put(2).putLong(m.sentAt)
                is Ack -> b.put(3).putShort(m.messageId.toShort())
                is Profile -> b.put(4).putText(m.name, Beacon.MAX_NAME_BYTES)
                is SenderKey -> b.put(5).putInt(m.epoch).put(m.key)
                is Roster -> {
                    val list = m.members.take(MAX_ROSTER)
                    b.put(6).put(list.size.toByte())
                    list.forEach {
                        b.putLong(it.id.value).put((it.address?.size ?: 0).toByte())
                        it.address?.let(b::put)
                        b.putShort(it.port.toShort())
                    }
                }
                is FloorTake -> b.put(7).putInt(m.turn)
                is FloorRelease -> b.put(8).putInt(m.turn)
                is ReceiverReport -> b.put(9).put(m.lossPercent.coerceIn(0, 100).toByte())
                    .putShort(m.jitterMs.coerceIn(0, 30_000).toShort())
                Bye -> b.put(10)
            }
            return b.array().copyOf(b.position())
        }

        fun decode(data: ByteArray): Pair<Int, Control>? = Wire.parse {
            val b = ByteBuffer.wrap(data)
            val id = b.short.toInt() and 0xffff
            val message: Control = when (b.get().toInt()) {
                1 -> Ping(b.long)
                2 -> Pong(b.long)
                3 -> Ack(b.short.toInt() and 0xffff)
                4 -> Profile(b.text())
                5 -> SenderKey(b.int, b.bytes(32))
                6 -> {
                    val n = b.get().toInt()
                    require(n in 0..MAX_ROSTER)
                    Roster(List(n) {
                        val peer = PeerId(b.long)
                        val len = b.get().toInt()
                        require(len == 0 || len == 4 || len == 16)
                        val address = if (len == 0) null else b.bytes(len)
                        Member(peer, address, b.short.toInt() and 0xffff)
                    })
                }
                7 -> FloorTake(b.int)
                8 -> FloorRelease(b.int)
                9 -> ReceiverReport(b.get().toInt().coerceIn(0, 100), b.short.toInt().coerceAtLeast(0))
                10 -> Bye
                else -> return null
            }
            id to message
        }
    }
}
