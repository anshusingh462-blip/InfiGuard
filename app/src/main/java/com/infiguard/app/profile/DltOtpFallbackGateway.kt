package com.infiguard.app.profile

/**
 * Tier 3 Paid DLT SMS / WhatsApp OTP Fallback.
 * Kept DISABLED by default via FeatureFlags.ENABLE_PAID_DLT_OTP_FALLBACK = false
 * so InfiGuard operates at ₹0 cost until you choose to enable a paid provider.
 */
object DltOtpFallbackGateway {
    fun isEnabled(): Boolean = FeatureFlags.ENABLE_PAID_DLT_OTP_FALLBACK

    suspend fun requestOtp(phoneE164: String): Boolean {
        if (!FeatureFlags.ENABLE_PAID_DLT_OTP_FALLBACK) return false
        // Future hook: POST to Indian DLT SMS / WhatsApp Auth API when enabled
        return false
    }

    suspend fun verifyOtp(phoneE164: String, code: String): Boolean {
        if (!FeatureFlags.ENABLE_PAID_DLT_OTP_FALLBACK) return false
        return false
    }
}
