package com.infiguard.app

import com.infiguard.app.consensus.CallVerdict
import com.infiguard.app.consensus.CommunityNameResolver
import com.infiguard.app.consensus.ContactTagVote
import com.infiguard.app.consensus.PeerVote
import com.infiguard.app.consensus.QuorumEvaluator
import com.infiguard.app.fast.FastNumberIndex
import com.infiguard.app.fast.FastPrefixGate
import com.infiguard.app.security.OfflinePhishingGuard
import org.junit.Assert.*
import org.junit.Test

class InfiGuardCoreTests {
    @Test
    fun fastNumberIndex_packsAndFindsE164() {
        val index = FastNumberIndex.buildSortedIndex(listOf("+919876543210", "+911234567890"))
        assertTrue(FastNumberIndex.contains(index, FastNumberIndex.packE164ToLong("+919876543210")))
        assertFalse(FastNumberIndex.contains(index, FastNumberIndex.packE164ToLong("+919999999999")))
    }

    @Test
    fun fastPrefixGate_hitsAddedPrefix() {
        val gate = FastPrefixGate()
        val p = gate.prefix20("+919876543210")
        gate.add(p)
        assertTrue(gate.mightExist("+919876543210"))
    }

    @Test
    fun quorumEvaluator_allowsSavedContactEvenWithSpamVotes() {
        val now = 1_700_000_000L
        val votes = List(10) { PeerVote(now, 1.0) }
        assertEquals(CallVerdict.ALLOW, QuorumEvaluator.evaluate(true, votes, now))
        assertEquals(CallVerdict.AUTO_BLOCK, QuorumEvaluator.evaluate(false, votes, now))
    }

    @Test
    fun communityNameResolver_requiresConsensus() {
        val now = 1_700_000_000L
        val votes = listOf(
            ContactTagVote("Ramesh Plumber", 1.0, now),
            ContactTagVote("ramesh plumber", 1.0, now),
            ContactTagVote("Ramesh Plumber", 1.0, now),
            ContactTagVote("Random", 1.0, now)
        )
        val result = CommunityNameResolver.resolveBestName(votes, now)
        assertEquals("Ramesh Plumber", result?.displayName)
        assertEquals(3, result?.confidenceVotes)
    }

    @Test
    fun phishingGuard_flagsLookalikeBankDomains() {
        assertEquals(OfflinePhishingGuard.LinkVerdict.SAFE_OR_UNKNOWN, OfflinePhishingGuard.inspectUrl("https://sbi.co.in/login"))
        assertEquals(OfflinePhishingGuard.LinkVerdict.HIGH_RISK_PHISHING, OfflinePhishingGuard.inspectUrl("https://sbi-kyc-update.top/verify"))
    }
}
