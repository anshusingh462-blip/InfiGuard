package com.infiguard.app.profile

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.infiguard.app.crypto.KeyManager
import com.infiguard.app.data.LocalDb
import kotlinx.coroutines.*

class SimStateReceiver : BroadcastReceiver() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != "android.intent.action.SIM_STATE_CHANGED") return
        val appCtx = context.applicationContext
        scope.launch {
            val profile = LocalDb.getProfile() ?: return@launch
            if (!profile.isPhoneVerified) return@launch
            val stillValid = SimBindingManager.isSimStillBound(
                appCtx, profile.boundSubId, profile.simFingerprint, profile.phoneE164, KeyManager.getPubKeyHex(appCtx)
            )
            if (!stillValid) LocalDb.invalidateSimBinding()
        }
    }
}
