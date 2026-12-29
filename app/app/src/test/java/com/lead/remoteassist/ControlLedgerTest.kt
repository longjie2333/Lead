package com.lead.remoteassist

import org.junit.Assert.*
import org.junit.Test

class ControlLedgerTest {
    @Test fun duplicateAndEvictedIdsRemainSpent() {
        val ledger = ControlLedger()
        ledger.enter("session/permission")
        val first = requireNotNull(ledger.claim(1, "tap"))
        assertNull(ledger.claim(1, "tap"))
        first.result = ControlResult.COMPLETED
        assertEquals(ControlResult.COMPLETED, ledger.find(1)?.result)
        for (id in 2L..70L) assertNotNull(ledger.claim(id, "home"))
        assertNull(ledger.find(1))
        assertNull(ledger.claim(1, "tap"))
    }

    @Test fun missingPredecessorStopsTheScope() {
        val ledger = ControlLedger()
        ledger.enter("session/permission")
        assertNull(ledger.claim(2, "home"))
        assertNull(ledger.claim(1, "tap"))
        ledger.enter("new-session/permission")
        assertNotNull(ledger.claim(1, "tap"))
    }

    @Test fun epochResetAllowsANewSequence() {
        val ledger = ControlLedger()
        ledger.enter("session/old")
        ledger.claim(1, "tap")
        ledger.enter("session/new")
        assertNull(ledger.find(1))
        assertNotNull(ledger.claim(1, "home"))
        assertNull(ledger.claim(0, "home"))
        assertNull(ledger.claim(9_007_199_254_740_992, "home"))
    }
}
