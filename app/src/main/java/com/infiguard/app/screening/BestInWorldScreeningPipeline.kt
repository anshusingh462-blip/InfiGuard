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
import com.infiguard.app.sync.IncomingBeaconCache
import com.infiguard.app.security.DigitalArrestGuard
import com.infiguard.app.sync.NostrRelaySyncWorker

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
        // 0. Hard-allow Government, Official Banking (1600/1800), and Essential Services (cannot be flagged)
        ProtectedServicesRegistry.getProtectedLabel(e164)?.let { protectedLabel ->
            return FastCallScreeningService.ScreenResult(CallVerdict.ALLOW, protectedLabel, "Protected Official Service")
        }

        val packed = FastNumberIndex.packE164ToLong(e164)

        if (FastNumberIndex.contains(LocalDb.localWhitelistIndex, packed)) {
            return FastCallScreeningService.ScreenResult(CallVerdict.ALLOW, "VIP Whitelisted Caller", TelecomCircleLookup.lookup(e164))
        }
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
        val prefs = context.getSharedPreferences("infiguard_prefs", Context.MODE_PRIVATE)
        val baseStrict = prefs.getBoolean("strict_mode", false)
        val sim2StrictOnly = prefs.getBoolean("strict_sim2_only", false)
        val accountId = runCatching { callDetails.accountHandle?.id }.getOrNull() ?: ""
        val strictMode = baseStrict || (sim2StrictOnly && (accountId.endsWith("1") || accountId.contains("sim2", ignoreCase = true)))
        val claimsBank = cnapName?.contains("bank", ignoreCase = true) == true
        if (claimsBank && !e164.startsWith("+911600")) {
            val bankVerdict = if (strictMode) CallVerdict.AUTO_BLOCK else CallVerdict.WARN
            return FastCallScreeningService.ScreenResult(bankVerdict, cnapName, "Warning: Not an official 1600 bank number")
        }

        val numberHash = NumberHasher.hashE164(e164)
            ?: return FastCallScreeningService.ScreenResult(CallVerdict.ALLOW, cnapName, null)

        val nowSec = System.currentTimeMillis() / 1000L
        var ownerInfo = if (prefixGate.mightExist(e164)) LocalDb.getSyncedCallerNameInfo(numberHash) else null
        var communityName = if (cnapName == null && ownerInfo == null && prefixGate.mightExist(e164)) {
            CommunityNameResolver.resolveBestName(LocalDb.getCommunityContactTags(numberHash), nowSec, minVotes = 1)
        } else null

        val cachedBeacon = IncomingBeaconCache.getFresh(numberHash)
        var directBeaconName: String? = cachedBeacon?.first
        var directBeaconReason: String? = cachedBeacon?.second

        // If caller is not yet known locally, race direct InfiGuard call-beacon + Nostr directory BEFORE call UI appears
        if (directBeaconName == null && ownerInfo == null && communityName == null) {
            val ownHash = runCatching { LocalDb.getProfile()?.phoneE164?.let { NumberHasher.hashE164(it) } }.getOrNull()
            val (bName, bReason) = runCatching {
                NostrRelaySyncWorker.fastCallLookup(context, numberHash, ownHash, timeoutMs = 1_400L)
            }.getOrDefault(null to null)

            directBeaconName = bName
            directBeaconReason = bReason
            ownerInfo = LocalDb.getSyncedCallerNameInfo(numberHash)
            if (ownerInfo == null && directBeaconName == null) {
                communityName = CommunityNameResolver.resolveBestName(LocalDb.getCommunityContactTags(numberHash), nowSec, minVotes = 1)
            }
        }

        var verdict = QuorumEvaluator.evaluate(false, LocalDb.getPeerVotes(numberHash), nowSec)
        if (strictMode && verdict == CallVerdict.WARN) verdict = CallVerdict.AUTO_BLOCK
        if (verdict == CallVerdict.AUTO_BLOCK) {
            LocalDb.queueGuardianAlertAsync(context, "Auto-blocked high-quorum scam", e164)
            return FastCallScreeningService.ScreenResult(CallVerdict.AUTO_BLOCK, null, "High spam quorum")
        }

        val finalName = directBeaconName ?: ownerInfo?.displayName ?: communityName?.displayName ?: cnapName
        val circle = TelecomCircleLookup.lookup(e164)
        val arrestWarn = DigitalArrestGuard.buildSafetyWarningIfApplicable(context, e164, finalName == null || verdict == CallVerdict.WARN)
        val quietSilence = QuietHoursHelper.isCurrentlyQuietHours(context) && finalName == null
        val reason = when {
            quietSilence -> "Quiet Hours Silenced • $circle"
            arrestWarn != null -> arrestWarn
            verdict == CallVerdict.WARN -> "Suspected Spam • $circle"
            directBeaconReason != null -> "$directBeaconReason • $circle"
            ownerInfo != null -> "Verified InfiGuard Profile • $circle"
            communityName != null -> "Community (${communityName.confidenceVotes} match) • $circle"
            cnapName != null -> "Network Verified (CNAP) • $circle"
            else -> circle
        }
        return FastCallScreeningService.ScreenResult(verdict, finalName, reason, silenceCall = quietSilence)
    }
}
