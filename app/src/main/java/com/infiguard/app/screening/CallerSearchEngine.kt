package com.infiguard.app.screening

import com.infiguard.app.consensus.CallVerdict
import com.infiguard.app.consensus.CommunityNameResolver
import com.infiguard.app.consensus.QuorumEvaluator
import com.infiguard.app.crypto.NumberHasher
import com.infiguard.app.data.LocalDb
import com.infiguard.app.fast.ContactAllowlistCache
import com.infiguard.app.fast.FastNumberIndex
import java.util.concurrent.ConcurrentHashMap

data class CallerSearchResult(
    val query: String,
    val matchedName: String,
    val statusLabel: String,
    val details: String = ""
)

object CallerSearchEngine {
    private data class CachedEntry(val result: CallerSearchResult, val cachedAtMs: Long)
    private val hotCache = ConcurrentHashMap<String, CachedEntry>()
    private const val HOT_CACHE_TTL_MS = 120_000L

    fun invalidateHotCache(e164: String? = null) {
        if (e164 == null) hotCache.clear() else hotCache.remove(e164)
    }

    suspend fun search(rawQuery: String, bypassHotCache: Boolean = false): List<CallerSearchResult> {
        val q = rawQuery.trim()
        if (q.isEmpty()) return emptyList()

        val looksLikeNumber = q.count { it.isDigit() } >= 7
        if (looksLikeNumber) {
            val e164 = NumberHasher.normalizeToE164(q) ?: return listOf(
                CallerSearchResult(q, "Invalid number format", "Use +91 or 10-digit format")
            )

            if (!bypassHotCache) {
                val cached = hotCache[e164]
                if (cached != null && System.currentTimeMillis() - cached.cachedAtMs < HOT_CACHE_TTL_MS) {
                    return listOf(cached.result)
                }
            }

            // 1. Check own registered profile on this device (instant)
            ProtectedServicesRegistry.getProtectedLabel(e164)?.let { protectedLabel ->
                return listOf(
                    CallerSearchResult(
                        query = e164,
                        matchedName = protectedLabel,
                        statusLabel = "Protected Official Service (Cannot Be Flagged)",
                        details = "Number: $e164 • Official Govt / Banking / Essential Service"
                    )
                )
            }

            val ownProfile = runCatching { LocalDb.getProfile() }.getOrNull()
            if (ownProfile != null && ownProfile.phoneE164 == e164) {
                val badge = if (!ownProfile.googleEmail.isNullOrBlank()) "Google & SIM Verified" else "SIM Verified"
                val extra = buildList {
                    add("Source: Registered on this device")
                    ownProfile.company?.takeIf { it.isNotBlank() }?.let { add("Company: $it") }
                    add("Public Directory Sync: ${if (ownProfile.shareNamePublicly) "Enabled" else "Private"}")
                }.joinToString(" • ")
                val res = CallerSearchResult(e164, ownProfile.displayName, "Registered InfiGuard Profile ($badge)", extra)
                hotCache[e164] = CachedEntry(res, System.currentTimeMillis())
                return listOf(res)
            }

            // 2. O(log N) packed Long binarySearch in L1 cache for blocklist & contacts
            val packed = FastNumberIndex.packE164ToLong(e164)
            val isWhitelisted = FastNumberIndex.contains(LocalDb.localWhitelistIndex, packed)
            val isBlocked = !isWhitelisted && FastNumberIndex.contains(LocalDb.localBlockIndex, packed)
            val circleInfo = TelecomCircleLookup.lookup(e164)
            val savedNote = LocalDb.getCallNote(e164)
            val inContacts = FastNumberIndex.contains(ContactAllowlistCache.sortedIndex, packed)

            // 3. O(1) 128KB L2-cache FastPrefixGate check before hitting Argon2id + SQLCipher
            val maybeInDb = LocalDb.prefixGate.mightExist(e164)
            if (!maybeInDb && !isBlocked) {
                val res = when {
                    isWhitelisted -> CallerSearchResult(e164, "VIP Whitelisted Caller", "Always Allowed (VIP)", listOfNotNull("Number: $e164", circleInfo, savedNote?.let { "Note: $it" }).joinToString(" • "))
                    inContacts -> CallerSearchResult(e164, "Saved in Your Contacts", "Allowed (Saved Contact)", listOfNotNull("Number: $e164", circleInfo, savedNote?.let { "Note: $it" }).joinToString(" • "))
                    else -> CallerSearchResult(e164, "Unknown Number", "Not registered in InfiGuard directory", listOfNotNull("Number: $e164", circleInfo, "Spam Reports: 0", savedNote?.let { "Note: $it" }).joinToString(" • "))
                }
                hotCache[e164] = CachedEntry(res, System.currentTimeMillis())
                return listOf(res)
            }

            // 4. Full Argon2id + SQLCipher lookup (cached in NumberHasher LRU)
            val hash = NumberHasher.hashE164(e164) ?: return emptyList()
            val nowSec = System.currentTimeMillis() / 1000L
            val votes = LocalDb.getPeerVotes(hash)
            val verdict = QuorumEvaluator.evaluate(false, votes, nowSec)
            val ownerInfo = LocalDb.getSyncedCallerNameInfo(hash)
            val ownerName = ownerInfo?.displayName
            val commTags = LocalDb.getCommunityContactTags(hash)
            val commName = if (ownerName == null) {
                CommunityNameResolver.resolveBestName(commTags, nowSec, minVotes = 1)?.displayName
            } else null

            val title = ownerName ?: commName
                ?: if (isBlocked) "Blocked by You" else if (inContacts) "Saved in Your Contacts" else "Unknown Number"

            val status = when {
                isWhitelisted -> "VIP Whitelisted (Always Allow)"
                isBlocked -> "Auto-Blocked Locally"
                verdict == CallVerdict.AUTO_BLOCK -> "High Spam Risk (${votes.size} peer reports)"
                verdict == CallVerdict.WARN -> "Suspected Spam (${votes.size} peer reports)"
                ownerInfo != null -> "Registered InfiGuard User (Verified)"
                commName != null -> if (inContacts) "In Your Contacts • Shared Name" else "From Other User's Contacts (${commTags.size} match${if (commTags.size == 1) "" else "es"})"
                inContacts -> "Allowed (Saved Contact)"
                else -> "Not registered in InfiGuard directory"
            }

            val details = buildList {
                add("Number: $e164")
                add(circleInfo)
                if (ownerInfo != null) add("Source: Decentralized Nostr Directory")
                else if (commName != null) add("Source: Community Contact Tag")
                if (inContacts) add("In Contacts: Yes")
                add("Spam Reports: ${votes.size}")
                if (!savedNote.isNullOrBlank()) add("Note: $savedNote")
            }.joinToString(" • ")

            val res = CallerSearchResult(e164, title, status, details)
            hotCache[e164] = CachedEntry(res, System.currentTimeMillis())
            return listOf(res)
        }

        // Name search
        val ownProfile = runCatching { LocalDb.getProfile() }.getOrNull()
        val ownMatch = ownProfile?.takeIf { it.displayName.contains(q, ignoreCase = true) }
        val matches = LocalDb.searchNames(q)
        val results = mutableListOf<CallerSearchResult>()
        if (ownMatch != null) {
            results += CallerSearchResult(
                query = ownMatch.phoneE164,
                matchedName = ownMatch.displayName,
                statusLabel = "Your Registered Profile",
                details = if (!ownMatch.googleEmail.isNullOrBlank()) "Google & SIM Verified" else "SIM Verified"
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
