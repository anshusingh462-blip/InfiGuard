package com.infiguard.app.consensus

import kotlin.math.exp
import kotlin.math.ln

data class ContactTagVote(val label: String, val trustScore: Double, val updatedAtSec: Long)
data class SuggestedNameResult(val displayName: String, val confidenceVotes: Int)

object CommunityNameResolver {
    private const val MIN_CONSENSUS_VOTES = 3
    private const val HALF_LIFE_SEC = 90.0 * 86_400.0
    private val BLOCKED_GENERIC_LABELS = setOf(
        "mom", "dad", "maa", "papa", "bro", "sis", "home", "office", "me", "my number", "unknown", "test"
    )

    fun cleanContactLabel(raw: String): String? {
        val cleaned = raw.replace(Regex("[\\p{Cntrl}✓✔☑]"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(40)
        if (cleaned.length < 3) return null
        if (cleaned.all { it.isDigit() || it == '+' || it == '-' }) return null
        if (cleaned.lowercase() in BLOCKED_GENERIC_LABELS) return null
        return cleaned
    }

    fun resolveBestName(votes: List<ContactTagVote>, nowSec: Long): SuggestedNameResult? {
        if (votes.size < MIN_CONSENSUS_VOTES) return null
        val lambda = ln(2.0) / HALF_LIFE_SEC
        val buckets = HashMap<String, MutableList<ContactTagVote>>()

        for (v in votes) {
            val clean = cleanContactLabel(v.label) ?: continue
            buckets.getOrPut(clean.lowercase()) { mutableListOf() }.add(v.copy(label = clean))
        }

        var bestLabel: String? = null
        var bestWeight = 0.0
        var bestCount = 0

        for ((_, group) in buckets) {
            if (group.size < MIN_CONSENSUS_VOTES) continue
            val weight = group.sumOf { vote ->
                val age = (nowSec - vote.updatedAtSec).coerceAtLeast(0L).toDouble()
                vote.trustScore.coerceIn(0.1, 1.0) * exp(-lambda * age)
            }
            if (weight > bestWeight) {
                bestWeight = weight
                bestCount = group.size
                bestLabel = group.groupingBy { it.label }.eachCount().maxByOrNull { it.value }?.key
            }
        }
        return bestLabel?.let { SuggestedNameResult(it, bestCount) }
    }
}
