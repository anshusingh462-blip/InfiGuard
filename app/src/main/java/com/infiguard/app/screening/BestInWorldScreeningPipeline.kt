package com.infiguard.app.screening

import android.content.Context
import android.telecom.Call
import com.infiguard.app.consensus.CallVerdict
import com.infiguard.app.consensus.CommunityNameResolver
import com.infiguard.app.consensus.QuorumEvaluator
import com.infiguard.app.crypto.NumberHasher
import com.infiguard.app.data.LocalDb
import com.infiguard.app.fast.DeliveryContextCache
import com.infiguard.app.fast.FastNumberIndex
import com.infiguard.app.fast.FastPrefixGate

object BestInWorldScreeningPipeline {
    private val EMERGENCY_NUMBERS = setOf("112", "100", "101", "102", "108", "1930", "911", "999")

    suspend fun evaluate(
        context: Context,
        e164: String,
        callDetails: Call.Details,
        contactsIndex: LongArray,
        localBlockIndex: LongArray,
        prefixGate: FastPrefixGate
    ): FastCallScreeningService.ScreenResult {
        // 0. Hard-allow emergency & cyber-fraud helplines (legal safety mandate)
        val digitsOnly = e164.filter { it.isDigit() }
        if (digitsOnly in EMERGENCY_NUMBERS) {
            return FastCallScreeningService.ScreenResult(CallVerdict.ALLOW, "Emergency / Helpline", null)
        }

        val packed = FastNumberIndex.packE164ToLong(e164)

        if (FastNumberIndex.contains(contactsIndex, packed)) {
            return FastCallScreeningService.ScreenResult(CallVerdict.ALLOW, null, null)
        }
        if (FastNumberIndex.contains(localBlockIndex, packed)) {
            return FastCallScreeningService.ScreenResult(CallVerdict.AUTO_BLOCK, null, "Blocked locally")
        }
        if (DeliveryContextCache.isTemporaryDeliveryNumber(packed)) {
            return FastCallScreeningService.ScreenResult(CallVerdict.ALLOW, "Delivery / Ride Partner", "Matched recent SMS")
        }

        val cnapName = callDetails.callerDisplayName?.takeIf { it.isNotBlank() }
        val strictMode = context.getSharedPreferences("infiguard_prefs", Context.MODE_PRIVATE).getBoolean("strict_mode", false)
        val claimsBank = cnapName?.contains("bank", ignoreCase = true) == true
        if (claimsBank && !e164.startsWith("+911600")) {
            val bankVerdict = if (strictMode) CallVerdict.AUTO_BLOCK else CallVerdict.WARN
            return FastCallScreeningService.ScreenResult(bankVerdict, cnapName, "Warning: Not an official 1600 bank number")
        }

        if (!prefixGate.mightExist(e164)) {
            return FastCallScreeningService.ScreenResult(CallVerdict.ALLOW, cnapName, if (cnapName != null) "Network Verified (CNAP)" else null)
        }

        val numberHash = NumberHasher.hashE164(e164)
            ?: return FastCallScreeningService.ScreenResult(CallVerdict.ALLOW, cnapName, null)

        val nowSec = System.currentTimeMillis() / 1000L
        var verdict = QuorumEvaluator.evaluate(false, LocalDb.getPeerVotes(numberHash), nowSec)
        if (strictMode && verdict == CallVerdict.WARN) verdict = CallVerdict.AUTO_BLOCK
        if (verdict == CallVerdict.AUTO_BLOCK) {
            LocalDb.queueGuardianAlertAsync(context, "Auto-blocked high-quorum scam", e164)
            return FastCallScreeningService.ScreenResult(CallVerdict.AUTO_BLOCK, null, "High spam quorum")
        }

        val ownerInfo = LocalDb.getSyncedCallerNameInfo(numberHash)
        val ownerName = ownerInfo?.displayName
        val communityName = if (cnapName == null && ownerName == null) {
            CommunityNameResolver.resolveBestName(LocalDb.getCommunityContactTags(numberHash), nowSec)
        } else null

        val finalName = cnapName ?: ownerName ?: communityName?.displayName
        val reason = when {
            verdict == CallVerdict.WARN -> "Suspected Spam (Peer Reports)"
            cnapName != null -> "Network Verified (CNAP)"
            ownerInfo != null -> if (!ownerInfo.verifiedEmail.isNullOrBlank()) "Verified: ${ownerInfo.verifiedEmail}" else "Verified Profile"
            communityName != null -> "Community Suggested (${communityName.confidenceVotes} peers)"
            else -> "Unknown Caller"
        }
        return FastCallScreeningService.ScreenResult(verdict, finalName, reason)
    }
}
