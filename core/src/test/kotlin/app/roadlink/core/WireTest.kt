package app.roadlink.core

import app.roadlink.core.wire.*
import java.util.Random
import org.junit.Assert.*
import org.junit.Test

class WireTest {
    private val id = PeerId(0x1122334455667788)
    private val key = ByteArray(32) { it.toByte() }

    @Test fun `control messages round trip`() {
        val messages = listOf(
            Control.Ping(123456789L), Control.Pong(-1L), Control.Ack(65535), Control.Profile("Budi 🏍"),
            Control.Roster(listOf(Control.Member(id, byteArrayOf(10, 0, 0, 1), 47630), Control.Member(PeerId(-3), null, 0))),
            Control.FloorTake(7), Control.FloorRelease(9), Control.ReceiverReport(12, 340), Control.Bye,
        )
        for (m in messages) assertEquals(42 to m, Control.decode(Control.encode(42, m)))
        val k = Control.decode(Control.encode(1, Control.SenderKey(5, key)))!!.second as Control.SenderKey
        assertArrayEquals(key, k.key)
    }

    @Test fun `beacon round trips and authenticates`() {
        val b = Beacon.create(id, ByteArray(8) { 1 }, 47630, "x".repeat(80), key)
        val raw = b.encode()
        val parsed = Beacon.parse(raw, Wire.readHeader(raw)!!.sender)!!
        assertEquals(47630, parsed.port)
        assertEquals(48, parsed.name.length)
        assertTrue(parsed.authentic(key))
        assertFalse(parsed.authentic(ByteArray(32)))
    }

    @Test fun `relay round trips and rejects tampering`() {
        val raw = Relay(id, false, listOf(PeerId(1), PeerId(2)), byteArrayOf(9, 8, 7)).encode(key)
        val parsed = Relay.parse(raw, Wire.readHeader(raw)!!, key)!!
        assertEquals(listOf(PeerId(1), PeerId(2)), parsed.destinations)
        assertArrayEquals(byteArrayOf(9, 8, 7), parsed.inner)
        raw[raw.size - 9]++
        assertNull(Relay.parse(raw, Wire.readHeader(raw)!!, key))
    }

    @Test fun `voice is sealed and never plaintext on the wire`() {
        val sealer = VoiceSealer(id, 99, key)
        val payload = "this is opus audio data".toByteArray()
        val raw = sealer.seal(3, false, payload)
        assertFalse(String(raw, Charsets.ISO_8859_1).contains("opus"))
        val f = VoiceOpener(99, key).open(raw)!!
        assertEquals(3, f.turn); assertEquals(0L, f.seq); assertFalse(f.last)
        assertArrayEquals(payload, f.payload)
        assertNull(VoiceOpener(99, ByteArray(32)).open(raw))
        assertTrue(VoiceOpener(99, key).open(sealer.seal(3, true, payload))!!.last)
    }

    @Test fun `random garbage never throws`() {
        val r = Random(1)
        repeat(20_000) {
            val b = ByteArray(r.nextInt(200)).also(r::nextBytes)
            if (b.size > 3) { b[0] = 'R'.code.toByte(); b[1] = 'L'.code.toByte(); b[2] = (0x10 or r.nextInt(16)).toByte() }
            val h = Wire.readHeader(b)
            Control.decode(b); Beacon.parse(b, id); Hello.parse(b, id); HelloAck.parse(b, id); Reject.parse(b)
            VoiceOpener(1, key).open(b)
            if (h != null) Relay.parse(b, h, key)
        }
    }
}
