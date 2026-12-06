package com.infiguard.app.screening

import android.net.Uri
import android.os.Build
import android.telecom.CallRedirectionService
import android.telecom.PhoneAccountHandle
import androidx.annotation.RequiresApi
import com.infiguard.app.crypto.KeyManager
import com.infiguard.app.crypto.NumberHasher
import com.infiguard.app.data.LocalDb
import com.infiguard.app.overlay.CallerOverlayManager
import com.infiguard.app.sync.NostrEventSigner
import com.infiguard.app.sync.NostrRelayPool
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject

@RequiresApi(Build.VERSION_CODES.Q)
class UssdScamGuardService : CallRedirectionService() {
    private val forwardingRegex = Regex("""^(\*\*?21\*|\*401\*|\*\*67\*|\*\*61\*|\*\*62\*).+#?$""")
    private val beaconScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onPlaceCall(
        handle: Uri,
        initialPhoneAccount: PhoneAccountHandle,
        allowInteractiveResponse: Boolean
    ) {
        val dialed = Uri.decode(handle.schemeSpecificPart ?: "").trim()
        if (forwardingRegex.matches(dialed)) {
            cancelCall()
            CallerOverlayManager.showScamAlert(
                applicationContext,
                "Call-Forwarding Scam Blocked",
                "Dialing $dialed forwards your calls and OTPs to another number."
            )
        } else {
            // Never delay outgoing call setup
            placeCallUnmodified()
            sendDirectCallBeaconAsync(dialed)
        }
    }

    private fun sendDirectCallBeaconAsync(rawCallee: String) {
        beaconScope.launch {
            runCatching {
                LocalDb.init(applicationContext)
                val profile = LocalDb.getProfile() ?: return@launch
                if (!profile.shareNamePublicly || profile.displayName.isBlank()) return@launch
                val calleeE164 = NumberHasher.normalizeToE164(rawCallee) ?: return@launch
                val calleeHash = NumberHasher.hashE164(calleeE164) ?: return@launch
                val callerHash = NumberHasher.hashE164(profile.phoneE164) ?: return@launch
                val nowSec = System.currentTimeMillis() / 1000L
                val pubHex = KeyManager.getPubKeyHex(applicationContext)

                val payload = JSONObject().apply {
                    put("type", "call_beacon")
                    put("callerHash", callerHash)
                    put("name", profile.displayName)
                    put("company", profile.company ?: "")
                    put("ts", nowSec)
                    put("pk", pubHex)
                }.toString()

                val signed = NostrEventSigner.wrapPayloadToNostrEvent(
                    context = applicationContext,
                    payloadJson = payload,
                    createdAtSec = nowSec,
                    tTag = "infiguard-call",
                    dTagOverride = calleeHash
                )
                NostrRelayPool.broadcastEvent(signed)
            }
        }
    }
}
