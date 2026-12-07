package com.infiguard.app.security

import android.content.Context
import android.content.pm.PackageManager
import com.infiguard.app.screening.TelecomCircleLookup

object DigitalArrestGuard {
    private val REMOTE_ACCESS_PACKAGES = listOf(
        "com.anydesk.anydeskandroid" to "AnyDesk",
        "com.teamviewer.teamviewer.market.mobile" to "TeamViewer",
        "com.rustdesk.rustdesk" to "RustDesk",
        "com.sand.airdroid" to "AirDroid"
    )

    fun detectInstalledRemoteApps(context: Context): List<String> {
        val pm = context.packageManager
        return REMOTE_ACCESS_PACKAGES.mapNotNull { (pkg, label) ->
            val installed = runCatching {
                pm.getPackageInfo(pkg, 0)
                true
            }.getOrDefault(false)
            if (installed) label else null
        }
    }

    fun buildSafetyWarningIfApplicable(context: Context, e164: String, isUnknownOrWarn: Boolean): String? {
        if (!isUnknownOrWarn) return null
        val remoteApps = detectInstalledRemoteApps(context)
        val isIntl = TelecomCircleLookup.isInternational(e164)
        return when {
            remoteApps.isNotEmpty() ->
                "Digital Arrest / Screen-Share Guard: ${remoteApps.joinToString(", ")} detected. Never share screen, OTP, or UPI PIN with callers."
            isIntl ->
                "International Unknown Caller: Police/Courts/RBI never arrest or verify KYC over video/voice calls."
            else -> null
        }
    }
}
