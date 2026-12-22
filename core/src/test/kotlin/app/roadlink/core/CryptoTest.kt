package app.roadlink.core

import app.roadlink.core.channel.ChannelInvite
import app.roadlink.core.channel.ChannelKeys
import app.roadlink.core.channel.RoomCode
import app.roadlink.core.crypto.Aead
import app.roadlink.core.crypto.Ecdh
import app.roadlink.core.crypto.Hashing
import app.roadlink.core.crypto.ReplayWindow
import app.roadlink.core.crypto.toHex
import java.security.GeneralSecurityException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CryptoTest {
    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test fun `hkdf matches RFC 5869 case 1`() {
        val okm = Hashing.hkdf(ByteArray(22) { 0x0b }, hex("000102030405060708090a0b0c"), hex("f0f1f2f3f4f5f6f7f8f9"), 42)
        assertEquals("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865", okm.toHex())
    }

    @Test fun `aead matches RFC 8439 vector`() {
        val key = ByteArray(32) { (0x80 + it).toByte() }
        val aad = hex("50515253c0c1c2c3c4c5c6c7")
        val text = "Ladies and Gentlemen of the class of '99: If I could offer you only one tip for the future, sunscreen would be it."
        val sealed = Aead(key).seal(0x07000000, 0x4041424344454647, aad, aad.size, text.toByteArray())
        assertTrue(sealed.toHex().startsWith("d31a8d34648e60db7b86afbc53ef7ec2"))
        assertTrue(sealed.toHex().endsWith("1ae10b594f09e26a7e902ecbd0600691"))
    }

    @Test fun `aead rejects any change`() {
        val key = ByteArray(32) { it.toByte() }
        val aad = byteArrayOf(1, 2, 3)
        val sealed = Aead(key).seal(1, 5, aad, 3, "voice".toByteArray())
        val open = Aead(key)
        assertArrayEquals("voice".toByteArray(), open.open(1, 5, aad, 3, sealed, 0, sealed.size))
        for (i in sealed.indices) {
            val bad = sealed.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }
            assertNull(open.open(1, 5, aad, 3, bad, 0, bad.size))
        }
        assertNull(open.open(1, 6, aad, 3, sealed, 0, sealed.size))
        assertNull(open.open(1, 5, byteArrayOf(1, 2, 4), 3, sealed, 0, sealed.size))
    }

    @Test fun `ecdh agrees and refuses points off the curve`() {
        val a = Ecdh.generate()
        val b = Ecdh.generate()
        assertArrayEquals(Ecdh.agree(a, Ecdh.encode(b)), Ecdh.agree(b, Ecdh.encode(a)))
        val bad = Ecdh.encode(b).also { it[64] = (it[64].toInt() xor 1).toByte() }
        assertThrows(GeneralSecurityException::class.java) { Ecdh.agree(a, bad) }
    }

    @Test fun `replay window accepts reordering once`() {
        val w = ReplayWindow()
        assertTrue(w.accept(0)); assertTrue(w.accept(5)); assertTrue(w.accept(3))
        assertFalse(w.accept(3)); assertFalse(w.accept(5))
        assertTrue(w.accept(5000)); assertFalse(w.accept(5)); assertTrue(w.accept(4999)); assertFalse(w.accept(4999))
        assertFalse(w.accept(-1))
    }
}

class ChannelTest {
    private val code = RoomCode.parse(RoomCode.generate().raw)!!

    @Test fun `codes survive sloppy typing`() {
        val typed = code.formatted.lowercase().replace('0', 'o').replace('1', 'l').replace("-", " ")
        assertEquals(code, RoomCode.parse(typed))
    }

    @Test fun `typos are caught`() {
        var caught = 0
        var total = 0
        repeat(200) {
            val c = RoomCode.generate().raw
            for (i in c.indices) {
                val wrong = c.toCharArray().also { a -> a[i] = if (a[i] == '7') '8' else '7' }.concatToString()
                total++
                if (RoomCode.parse(wrong) == null) caught++
            }
        }
        assertEquals(total, caught)
        assertNull(RoomCode.parse("")); assertNull(RoomCode.parse("ABC"))
    }

    @Test fun `invite round trips and never carries a password`() {
        val invite = ChannelInvite(code, "Touring Bandung & Garut", true)
        assertEquals(invite, ChannelInvite.parse(invite.toUri()))
        assertEquals(code, ChannelInvite.parse(code.formatted)?.code)
        assertNull(ChannelInvite.parse("https://example.com"))
        assertNull(ChannelInvite.parse("roadlink://join?n=%zz&&&"))
    }

    @Test fun `password changes keys but not the tag`() {
        val open = ChannelKeys.derive(code, "", 10)
        val locked = ChannelKeys.derive(code, "rahasia", 10)
        assertArrayEquals(open.tag, locked.tag)
        assertNotEquals(open.handshakePsk.toHex(), locked.handshakePsk.toHex())
        val other = ChannelKeys.derive(RoomCode.generate(), "", 10)
        assertNotEquals(open.tag.toHex(), other.tag.toHex())
        assertTrue(open.wifiDirectName.startsWith("DIRECT-RL-") && open.wifiDirectName.length <= 32)
        assertTrue(open.wifiDirectPassphrase.length in 8..63)
    }
}
