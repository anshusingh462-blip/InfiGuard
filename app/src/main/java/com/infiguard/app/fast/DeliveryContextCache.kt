package com.infiguard.app.fast

import com.infiguard.app.crypto.NumberHasher
import java.util.concurrent.ConcurrentHashMap

object DeliveryContextCache {
    private const val TTL_MS = 4 * 60 * 60 * 1000L
    private val tempAllowed = ConcurrentHashMap<Long, Long>()

    private val DELIVERY_HINTS = listOf(
        "out for delivery", "arriving today", "delivery partner", "your ride", "otp for delivery"
    )
    private val PHONE_REGEX = Regex("""(?:\+91[\-\s]?)?[6-9]\d{9}""")

    fun onLocalSmsReceived(smsBody: String, nowMs: Long = System.currentTimeMillis()) {
        val lower = smsBody.lowercase()
        if (DELIVERY_HINTS.none { lower.contains(it) }) return

        PHONE_REGEX.findAll(smsBody).forEach { match ->
            val e164 = NumberHasher.normalizeToE164(match.value) ?: return@forEach
            tempAllowed[FastNumberIndex.packE164ToLong(e164)] = nowMs + TTL_MS
        }
    }

    fun isTemporaryDeliveryNumber(packedNumber: Long, nowMs: Long = System.currentTimeMillis()): Boolean {
        val expiry = tempAllowed[packedNumber] ?: return false
        if (nowMs > expiry) {
            tempAllowed.remove(packedNumber)
            return false
        }
        return true
    }
}
