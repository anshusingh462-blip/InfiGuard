package com.infiguard.app.profile

object FeatureFlags {
    // Tier 1 & Tier 2 are active at ₹0 cost.
    const val ENABLE_BIOMETRIC_BIND_LOCK = true
    const val ENABLE_PEER_VOUCHING = true

    // Tier 3 (Paid DLT SMS / WhatsApp OTP fallback) — DISABLED by default
    const val ENABLE_PAID_DLT_OTP_FALLBACK = false
}
