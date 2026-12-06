package com.infiguard.app.screening

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telephony.TelephonyManager
import com.infiguard.app.consensus.CallVerdict
import com.infiguard.app.fast.ContactAllowlistCache
import com.infiguard.app.fast.FastNumberIndex
import com.infiguard.app.overlay.CallerOverlayManager
import com.infiguard.app.overlay.PostCallOverlayManager
import com.infiguard.app.overlay.PostCallSuggestionEngine

object CallSessionTracker {
    @Volatile var lastNumberE164: String? = null
    @Volatile var lastResolvedName: String? = null
    @Volatile var lastVerdict: CallVerdict = CallVerdict.ALLOW
    @Volatile var offhookStartMs: Long = 0L
    @Volatile var wasAnswered: Boolean = false
}

class CallEndReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
        val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return

        when (state) {
            TelephonyManager.EXTRA_STATE_OFFHOOK -> {
                CallSessionTracker.wasAnswered = true
                CallSessionTracker.offhookStartMs = System.currentTimeMillis()
            }
            TelephonyManager.EXTRA_STATE_IDLE -> {
                val appCtx = context.applicationContext
                CallerOverlayManager.dismiss(appCtx)

                val e164 = CallSessionTracker.lastNumberE164 ?: return
                val packed = FastNumberIndex.packE164ToLong(e164)
                if (FastNumberIndex.contains(ContactAllowlistCache.sortedIndex, packed)) {
                    resetTracker()
                    return
                }

                val durationSec = if (CallSessionTracker.wasAnswered && CallSessionTracker.offhookStartMs > 0) {
                    (System.currentTimeMillis() - CallSessionTracker.offhookStartMs) / 1000L
                } else 0L

                val model = PostCallSuggestionEngine.buildSuggestions(
                    e164 = e164,
                    resolvedName = CallSessionTracker.lastResolvedName,
                    verdict = CallSessionTracker.lastVerdict,
                    callDurationSec = durationSec,
                    wasAnswered = CallSessionTracker.wasAnswered
                )
                PostCallOverlayManager.show(appCtx, model)
                resetTracker()
            }
        }
    }

    private fun resetTracker() {
        CallSessionTracker.lastNumberE164 = null
        CallSessionTracker.lastResolvedName = null
        CallSessionTracker.lastVerdict = CallVerdict.ALLOW
        CallSessionTracker.offhookStartMs = 0L
        CallSessionTracker.wasAnswered = false
    }
}
