package com.infiguard.app.screening

import android.os.Build
import android.telecom.Call
import android.telecom.CallScreeningService
import com.infiguard.app.consensus.CallVerdict
import com.infiguard.app.crypto.NumberHasher
import com.infiguard.app.data.LocalDb
import com.infiguard.app.fast.ContactAllowlistCache
import com.infiguard.app.fast.FastNumberIndex
import com.infiguard.app.overlay.CallerOverlayManager
import kotlinx.coroutines.*

class FastCallScreeningService : CallScreeningService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onScreenCall(callDetails: Call.Details) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            callDetails.callDirection != Call.Details.DIRECTION_INCOMING
        ) {
            return respondAllow(callDetails)
        }

        val rawNumber = callDetails.handle?.schemeSpecificPart ?: return respondAllow(callDetails)
        val e164 = NumberHasher.normalizeToE164(rawNumber) ?: return respondAllow(callDetails)

        if (FastNumberIndex.contains(ContactAllowlistCache.sortedIndex, FastNumberIndex.packE164ToLong(e164))) {
            serviceScope.launch {
                runCatching { LocalDb.logScreenedCall(e164, "Saved Contact", "ALLOW", "In Contacts") }
            }
            return respondAllow(callDetails)
        }

        serviceScope.launch {
            val result = withTimeoutOrNull(2200L) {
                BestInWorldScreeningPipeline.evaluate(
                    applicationContext,
                    e164,
                    callDetails,
                    ContactAllowlistCache.sortedIndex,
                    LocalDb.localBlockIndex,
                    LocalDb.prefixGate
                )
            } ?: ScreenResult(CallVerdict.ALLOW, null, null)

            CallSessionTracker.lastNumberE164 = e164
            CallSessionTracker.lastResolvedName = result.displayName
            CallSessionTracker.lastVerdict = result.verdict
            runCatching {
                LocalDb.logScreenedCall(
                    e164,
                    result.displayName ?: "Unknown Caller",
                    result.verdict.name,
                    result.reason ?: "Screened"
                )
            }

            withContext(Dispatchers.Main) {
                when (result.verdict) {
                    CallVerdict.AUTO_BLOCK -> {
                        respondToCall(
                            callDetails,
                            CallResponse.Builder().setDisallowCall(true).setRejectCall(true).setSkipNotification(true).build()
                        )
                    }
                    CallVerdict.WARN, CallVerdict.ALLOW -> {
                        // Pop up caller details BEFORE allowing the native incoming call window to appear
                        CallerOverlayManager.show(
                            applicationContext,
                            e164,
                            result.displayName ?: "Unknown Caller",
                            result.verdict == CallVerdict.WARN,
                            result.reason ?: "Not in directory"
                        )
                        if (result.silenceCall) {
                            respondToCall(callDetails, CallResponse.Builder().setSilenceCall(true).build())
                        } else {
                            respondAllow(callDetails)
                        }
                    }
                }
            }
        }
    }

    private fun respondAllow(callDetails: Call.Details) {
        respondToCall(callDetails, CallResponse.Builder().build())
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    data class ScreenResult(val verdict: CallVerdict, val displayName: String?, val reason: String?, val silenceCall: Boolean = false)
}
