package com.infiguard.app.consensus

import kotlin.math.exp
import kotlin.math.ln

data class PeerVote(val reportedAtSec: Long, val peerTrustWeight: Double)
enum class CallVerdict { ALLOW, WARN, AUTO_BLOCK }

object QuorumEvaluator {
    private const val HALF_LIFE_SEC = 30.0 * 86_400.0
    private const val MIN_DISTINCT_PEERS = 5
    private const val WARN_THRESHOLD = 2.5
    private const val BLOCK_THRESHOLD = 6.0

    fun evaluate(isSavedContact: Boolean, votes: List<PeerVote>, nowSec: Long): CallVerdict {
        if (isSavedContact || votes.size < MIN_DISTINCT_PEERS) return CallVerdict.ALLOW

        val lambda = ln(2.0) / HALF_LIFE_SEC
        val weightedScore = votes.sumOf { vote ->
            val ageSec = (nowSec - vote.reportedAtSec).coerceAtLeast(0L).toDouble()
            vote.peerTrustWeight.coerceIn(0.1, 1.0) * exp(-lambda * ageSec)
        }

        return when {
            weightedScore >= BLOCK_THRESHOLD -> CallVerdict.AUTO_BLOCK
            weightedScore >= WARN_THRESHOLD -> CallVerdict.WARN
            else -> CallVerdict.ALLOW
        }
    }
}
