package com.infiguard.app.screening

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telephony.TelephonyManager
import com.infiguard.app.consensus.CallVerdict
import com.infiguard.app.crypto.NumberHasher
import com.infiguard.app.data.LocalDb
import com.infiguard.app.fast.ContactAllowlistCache
import com.infiguard.app.fast.FastNumberIndex
import com.infiguard.app.overlay.CallerOverlayManager
import com.infiguard.app.overlay.PostCallOverlayManager
import com.infiguard.app.overlay.PostCallSuggestionEngine
import com.infiguard.app.sync.NostrRelaySyncWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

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
        val appCtx = context.applicationContext

        when (state) {
            TelephonyManager.EXTRA_STATE_RINGING -> {
                @Suppress("DEPRECATION")
                val rawNum = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)
                val e164 = rawNum?.let { NumberHasher.normalizeToE164(it) } ?: CallSessionTracker.lastNumberE164
                if (!e164.isNullOrBlank()) {
                    CallSessionTracker.lastNumberE164 = e164
                    val pending = goAsync()
                    CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                        try {
                            LocalDb.init(appCtx)
                            val local = CallerSearchEngine.search(e164).firstOrNull()
                            val resolved = if (local != null && local.matchedName != "Unknown Number") {
                                local
                            } else {
                                val hash = NumberHasher.hashE164(e164)
                                if (hash != null) NostrRelaySyncWorker.fastSearch(appCtx, hash)
                                CallerSearchEngine.search(e164, bypassHotCache = true).firstOrNull()
                            }
                            val name = resolved?.matchedName ?: "Unknown Caller"
                            val sub = resolved?.statusLabel ?: "Checking directory"
                            val isWarn = sub.contains("Spam", ignoreCase = true) || sub.contains("Blocked", ignoreCase = true)
                            CallSessionTracker.lastResolvedName = name
                            CallSessionTracker.lastVerdict = if (isWarn) CallVerdict.WARN else CallVerdict.ALLOW
                            CallerOverlayManager.show(appCtx, e164, name, isWarn, sub)
                        } finally {
                            pending.finish()
                        }
                    }
                }
            }
            TelephonyManager.EXTRA_STATE_OFFHOOK -> {
                CallSessionTracker.wasAnswered = true
                CallSessionTracker.offhookStartMs = System.currentTimeMillis()
                @Suppress("DEPRECATION")
                val rawNum = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)
                val e164 = CallSessionTracker.lastNumberE164 ?: rawNum?.let { NumberHasher.normalizeToE164(it) }
                if (!e164.isNullOrBlank()) {
                    CallSessionTracker.lastNumberE164 = e164
                    val name = CallSessionTracker.lastResolvedName ?: "Active Call"
                    CallerOverlayManager.show(appCtx, e164, name, CallSessionTracker.lastVerdict == CallVerdict.WARN, "InfiGuard Protected Call")
                }
            }
            TelephonyManager.EXTRA_STATE_IDLE -> {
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
