package com.infiguard.app.screening

import com.infiguard.app.consensus.CallVerdict
import com.infiguard.app.consensus.CommunityNameResolver
import com.infiguard.app.consensus.QuorumEvaluator
import com.infiguard.app.crypto.NumberHasher
import com.infiguard.app.data.LocalDb
import com.infiguard.app.fast.ContactAllowlistCache
import com.infiguard.app.fast.FastNumberIndex

data class CallerSearchResult(
    val query: String,
    val matchedName: String,
    val statusLabel: String
)

object CallerSearchEngine {
    suspend fun search(rawQuery: String): List<CallerSearchResult> {
        val q = rawQuery.trim()
        if (q.isEmpty()) return emptyList()

        val looksLikeNumber = q.count { it.isDigit() } >= 7
        if (looksLikeNumber) {
            val e164 = NumberHasher.normalizeToE164(q) ?: return listOf(
                CallerSearchResult(q, "Invalid number format", "Use +91 or 10-digit format")
            )
            val packed = FastNumberIndex.packE164ToLong(e164)
            if (FastNumberIndex.contains(ContactAllowlistCache.sortedIndex, packed)) {
                return listOf(CallerSearchResult(e164, "Saved in Your Contacts", "Allowed"))
            }
            if (FastNumberIndex.contains(LocalDb.localBlockIndex, packed)) {
                return listOf(CallerSearchResult(e164, "Blocked by You", "Auto-Blocked"))
            }
            val hash = NumberHasher.hashE164(e164) ?: return emptyList()
            val nowSec = System.currentTimeMillis() / 1000L
            val verdict = QuorumEvaluator.evaluate(false, LocalDb.getPeerVotes(hash), nowSec)
            val ownerInfo = LocalDb.getSyncedCallerNameInfo(hash)
            val ownerName = ownerInfo?.displayName
            val commName = if (ownerName == null) {
                CommunityNameResolver.resolveBestName(LocalDb.getCommunityContactTags(hash), nowSec)?.displayName
            } else null

            val title = ownerName ?: commName ?: "Unknown Number"
            val status = when (verdict) {
                CallVerdict.AUTO_BLOCK -> "High Spam Risk (Auto-Block)"
                CallVerdict.WARN -> "Suspected Spam (Peer Reports)"
                CallVerdict.ALLOW -> if (ownerInfo != null) "Verified: ${ownerInfo.verifiedEmail ?: "Profile"}" else if (commName != null) "Community Suggested" else "No reports found"
            }
            return listOf(CallerSearchResult(e164, title, status))
        }

        // Name search: privacy-safe (matches synced/community labels without exposing raw numbers)
        val matches = LocalDb.searchNames(q)
        return if (matches.isEmpty()) {
            listOf(CallerSearchResult(q, "No matching caller found", "Try Deep Search to sync latest relays"))
        } else {
            matches.map { name -> CallerSearchResult(q, name, "Matched in Encrypted Directory") }
        }
    }
}
