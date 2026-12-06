package com.infiguard.app.security

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.infiguard.app.fast.DeliveryContextCache
import com.infiguard.app.overlay.CallerOverlayManager

class DeliverySmsNotificationListener : NotificationListenerService() {
    private val smsPackages = setOf("com.google.android.apps.messaging", "com.samsung.android.messaging", "com.android.mms")
    private val urlRegex = Regex("""https?://[^\s]+""", RegexOption.IGNORE_CASE)

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        if (sbn.packageName !in smsPackages) return
        val text = sbn.notification.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: return

        DeliveryContextCache.onLocalSmsReceived(text)
        urlRegex.findAll(text).forEach { match ->
            if (OfflinePhishingGuard.inspectUrl(match.value) == OfflinePhishingGuard.LinkVerdict.HIGH_RISK_PHISHING) {
                CallerOverlayManager.showScamAlert(
                    applicationContext, "Phishing Link Detected in SMS", "Do not tap: ${match.value}"
                )
            }
        }
    }
}
