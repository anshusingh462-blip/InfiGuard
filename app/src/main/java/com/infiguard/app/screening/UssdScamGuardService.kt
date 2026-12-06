package com.infiguard.app.screening

import android.net.Uri
import android.os.Build
import android.telecom.CallRedirectionService
import android.telecom.PhoneAccountHandle
import androidx.annotation.RequiresApi
import com.infiguard.app.overlay.CallerOverlayManager

@RequiresApi(Build.VERSION_CODES.Q)
class UssdScamGuardService : CallRedirectionService() {
    private val forwardingRegex = Regex("""^(\*\*?21\*|\*401\*|\*\*67\*|\*\*61\*|\*\*62\*).+#?$""")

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
            placeCallUnmodified()
        }
    }
}
