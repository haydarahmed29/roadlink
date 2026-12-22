package app.roadlink.core

import app.roadlink.core.floor.FloorController
import app.roadlink.core.floor.FloorController.Change
import app.roadlink.core.wire.PeerId
import org.junit.Assert.*
import org.junit.Test

class FloorTest {
    private val a = PeerId(1)
    private val b = PeerId(2)
    private val c = PeerId(3)

    @Test fun `busy floor refuses a second talker until release`() {
        val f = FloorController(b)
        assertEquals(Change.Talking(a), f.onActivity(a, 1, 0))
        assertNull(f.request(10))
        assertEquals(Change.Idle, f.onRelease(a, 1))
        assertEquals(Change.Granted(2), f.request(20))
    }

    @Test fun `simultaneous claims converge on one talker everywhere`() {
        val fa = FloorController(a); val fb = FloorController(b); val fc = FloorController(c)
        val ta = fa.request(0)!!.turn; val tb = fb.request(0)!!.turn
        assertNull(fa.onActivity(b, tb, 5))
        assertEquals(Change.Preempted(a), fb.onActivity(a, ta, 5))
        fc.onActivity(b, tb, 5); fc.onActivity(a, ta, 6)
        assertEquals(listOf(a, a, a), listOf(fa, fb, fc).map { it.holder!!.peer })
    }

    @Test fun `silent talker times out and late packets do not reopen the floor`() {
        val f = FloorController(b)
        f.onActivity(a, 1, 0)
        assertNull(f.tick(900))
        assertEquals(Change.Idle, f.tick(1_000))
        f.onActivity(a, 2, 1_100)
        f.onRelease(a, 2)
        assertNull(f.onActivity(a, 2, 1_200))
        assertNull(f.holder)
    }

    @Test fun `departure frees the floor`() {
        val f = FloorController(b)
        f.onActivity(a, 1, 0)
        assertEquals(Change.Idle, f.onPeerGone(a))
        assertNotNull(f.request(1))
    }

    @Test fun `absurd turn numbers are ignored`() {
        val f = FloorController(b)
        assertNull(f.onActivity(a, Int.MAX_VALUE, 0))
        assertEquals(Change.Granted(1), f.request(0))
    }
}
