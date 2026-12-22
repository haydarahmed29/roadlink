package app.roadlink.core

import app.roadlink.core.mesh.LinkKind
import app.roadlink.core.session.*
import app.roadlink.core.session.WifiDirectPlanner.Action
import java.util.Random
import org.junit.Assert.*
import org.junit.Test

class SessionTest {
    @Test fun `lifecycle follows peers`() {
        var s: SessionState = SessionState.Offline
        fun go(i: SessionInput) { s = s.reduce(i) }
        go(SessionInput.Peers(3, 0, LinkKind.LAN)); assertEquals(SessionState.Offline, s)
        go(SessionInput.Start); assertEquals(SessionState.Starting, s)
        go(SessionInput.Ready); assertEquals(SessionState.Searching, s)
        go(SessionInput.Peers(2, 0, LinkKind.WIFI_DIRECT)); assertEquals(SessionState.Connected(2, LinkKind.WIFI_DIRECT), s)
        go(SessionInput.Peers(0, 2, null)); assertEquals(SessionState.Reconnecting, s)
        go(SessionInput.Peers(1, 1, LinkKind.LAN)); assertEquals(SessionState.Connected(1, LinkKind.LAN), s)
        go(SessionInput.Peers(0, 0, null)); assertEquals(SessionState.Searching, s)
        go(SessionInput.Start); assertEquals(SessionState.Searching, s)
        go(SessionInput.Stop); assertEquals(SessionState.Offline, s)
    }

    @Test fun `planner searches until linked and keeps a live group`() {
        val p = WifiDirectPlanner(Random(1))
        assertEquals(Action.JOIN, p.start(0))
        assertEquals(Action.NONE, p.tick(1_000, false, 0))
        val actions = (1..60).map { p.tick(it * 5_000L, false, 0) }.toSet()
        assertEquals(setOf(Action.NONE, Action.JOIN, Action.HOST), actions)
        assertEquals(Action.NONE, p.tick(400_000, true, 1))
        assertEquals("losing a member keeps the group", Action.NONE, p.tick(500_000, true, 0))
        assertEquals("losing the group starts over", Action.JOIN, p.tick(500_100, false, 0))
        p.stop()
        assertEquals(Action.NONE, p.tick(900_000, false, 0))
    }

    @Test fun `two phones starting together meet`() {
        repeat(50) { seed ->
            val a = WifiDirectPlanner(Random(seed * 7919L)); val b = WifiDirectPlanner(Random(seed * 104729L + 13))
            a.start(0); b.start(0)
            var overlap = 0
            var met = false
            for (t in 0L..240_000L step 500) {
                a.tick(t, false, 0); b.tick(t, false, 0)
                overlap = if (setOf(a.phase, b.phase) == setOf(WifiDirectPlanner.Phase.JOINING, WifiDirectPlanner.Phase.HOSTING)) overlap + 500 else 0
                if (overlap >= 8_000) { met = true; break }
            }
            assertTrue("seed $seed", met)
        }
    }
}
