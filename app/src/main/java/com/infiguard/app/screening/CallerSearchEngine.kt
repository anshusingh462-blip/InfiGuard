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
    val statusLabel: String,
    val details: String = ""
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

            val ownProfile = runCatching { LocalDb.getProfile() }.getOrNull()
            val packed = FastNumberIndex.packE164ToLong(e164)
            val isBlocked = FastNumberIndex.contains(LocalDb.localBlockIndex, packed)
            val inContacts = FastNumberIndex.contains(ContactAllowlistCache.sortedIndex, packed)

            val hash = NumberHasher.hashE164(e164) ?: return emptyList()
            val nowSec = System.currentTimeMillis() / 1000L
            val votes = LocalDb.getPeerVotes(hash)
            val verdict = QuorumEvaluator.evaluate(false, votes, nowSec)
            val ownerInfo = LocalDb.getSyncedCallerNameInfo(hash)
            val commTags = LocalDb.getCommunityContactTags(hash)
            val commName = if (ownerInfo == null) {
                CommunityNameResolver.resolveBestName(commTags, nowSec)?.displayName
            } else null

            // Own registered profile match
            if (ownProfile != null && ownProfile.phoneE164 == e164) {
                val badge = ownProfile.googleEmail?.takeIf { it.isNotBlank() } ?: "SIM Verified"
                val extra = buildList {
                    add("Source: Registered on this device")
                    ownProfile.company?.takeIf { it.isNotBlank() }?.let { add("Company: $it") }
                    add("Public Directory Sync: ${if (ownProfile.shareNamePublicly) "Enabled" else "Private"}")
                    add("Spam Reports: ${votes.size}")
                }.joinToString(" • ")
                return listOf(
                    CallerSearchResult(
                        query = e164,
                        matchedName = ownProfile.displayName,
                        statusLabel = "Registered InfiGuard Profile ($badge)",
                        details = extra
                    )
                )
            }

            val title = ownerInfo?.displayName
                ?: commName
                ?: if (isBlocked) "Blocked by You" else if (inContacts) "Saved in Your Contacts" else "Unknown Number"

            val status = when {
                isBlocked -> "Auto-Blocked Locally"
                verdict == CallVerdict.AUTO_BLOCK -> "High Spam Risk (${votes.size} peer reports)"
                verdict == CallVerdict.WARN -> "Suspected Spam (${votes.size} peer reports)"
                ownerInfo != null -> "Registered InfiGuard User (${ownerInfo.verifiedEmail?.takeIf { it.isNotBlank() } ?: "SIM Verified"})"
                commName != null -> if (inContacts) "In Contacts • Community Tag" else "Community Suggested (${commTags.size} tags)"
                inContacts -> "Allowed (Saved Contact)"
                else -> "Not registered in InfiGuard directory"
            }

            val details = buildList {
                add("Number: $e164")
                if (ownerInfo != null) add("Source: Decentralized Nostr Directory")
                else if (commName != null) add("Source: Community Contact Tag")
                if (inContacts) add("In Contacts: Yes")
                add("Spam Reports: ${votes.size}")
            }.joinToString(" • ")

            return listOf(CallerSearchResult(e164, title, status, details))
        }

        // Name search: include own profile + synced/community labels
        val ownProfile = runCatching { LocalDb.getProfile() }.getOrNull()
        val ownMatch = ownProfile?.takeIf { it.displayName.contains(q, ignoreCase = true) }
        val matches = LocalDb.searchNames(q)
        val results = mutableListOf<CallerSearchResult>()
        if (ownMatch != null) {
            results += CallerSearchResult(
                query = ownMatch.phoneE164,
                matchedName = ownMatch.displayName,
                statusLabel = "Your Registered Profile",
                details = ownMatch.googleEmail?.takeIf { it.isNotBlank() } ?: "SIM Verified"
            )
        }
        matches.filterNot { it == ownMatch?.displayName }.forEach { name ->
            results += CallerSearchResult(q, name, "Matched in Encrypted Directory")
        }
        return if (results.isEmpty()) {
            listOf(CallerSearchResult(q, "No matching registration found", "Try searching by full +91 phone number"))
        } else results
    }
}
