package dev.awgproxy.app

import org.junit.Assert.*
import org.junit.Test

class FailoverTest {
    @Test fun setupAndHandshakeShareOneTimeout() {
        val attempt = Failover.Attempt(1000L)
        assertEquals(8, attempt.secondsLeft(1000L))
        assertEquals(5000L, attempt.remainingMs(4000L))
        assertEquals(1, attempt.secondsLeft(8999L))
        assertEquals(0L, attempt.remainingMs(9000L))
        assertEquals(0, attempt.secondsLeft(9500L))
        assertEquals(8, Failover.Attempt(9500L).secondsLeft(9500L))
    }

    @Test fun startsAtSelectionAndWraps() {
        val cycle = Failover(3, 1)
        assertEquals(1, cycle.index)
        assertFalse(cycle.failed())
        assertEquals(2, cycle.index)
        assertFalse(cycle.failed())
        assertEquals(0, cycle.index)
        assertFalse(cycle.unavailable)
        assertTrue(cycle.failed())
        assertTrue(cycle.unavailable)
        assertEquals(1, cycle.index)
    }

    @Test fun recoveryRestartsCountingAtWorkingPeer() {
        val cycle = Failover(2, 0)
        repeat(2) {
            assertFalse(cycle.failed())
            assertTrue(cycle.failed())
            assertTrue(cycle.unavailable)
        }
        assertFalse(cycle.failed())
        assertTrue(cycle.unavailable)
        cycle.established()
        assertFalse(cycle.unavailable)
        assertEquals(1, cycle.index)
        assertFalse(cycle.failed())
        assertFalse(cycle.unavailable)
        assertEquals(0, cycle.index)
        assertTrue(cycle.failed())
    }

    @Test fun singleProfileRetriesAfterEachFailure() {
        val cycle = Failover(1, 0)
        assertTrue(cycle.failed())
        assertTrue(cycle.unavailable)
        assertEquals(0, cycle.index)
        cycle.established()
        assertFalse(cycle.unavailable)
    }
}
