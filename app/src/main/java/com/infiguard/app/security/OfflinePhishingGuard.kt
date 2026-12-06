package com.infiguard.app.security

import java.net.URI

object OfflinePhishingGuard {
    private val TRUSTED_BANK_DOMAINS = setOf("sbi.co.in", "hdfcbank.com", "icicibank.com", "axisbank.com", "npci.org.in")
    private val HIGH_RISK_TLDS = setOf(".top", ".xyz", ".buzz", ".click", ".loan", ".icu")
    private val SCAM_KEYWORDS = listOf("kyc", "digital-arrest", "customs-parcel", "pan-update", "electricity-cut")

    enum class LinkVerdict { SAFE_OR_UNKNOWN, SUSPICIOUS, HIGH_RISK_PHISHING }

    fun inspectUrl(rawUrl: String): LinkVerdict {
        val normalized = rawUrl.trim().lowercase()
        val host = runCatching { URI(normalized).host?.removePrefix("www.") }.getOrNull() ?: return LinkVerdict.SUSPICIOUS
        if (host in TRUSTED_BANK_DOMAINS) return LinkVerdict.SAFE_OR_UNKNOWN
        if (host.startsWith("xn--") || host.contains(".xn--")) return LinkVerdict.HIGH_RISK_PHISHING

        val mentionsBank = listOf("sbi", "hdfc", "icici", "axis", "upi", "paytm", "phonepe").any { host.contains(it) }
        val hasRiskyTld = HIGH_RISK_TLDS.any { host.endsWith(it) }
        val hasScamKeyword = SCAM_KEYWORDS.any { normalized.contains(it) }

        return when {
            mentionsBank || (hasRiskyTld && hasScamKeyword) -> LinkVerdict.HIGH_RISK_PHISHING
            hasRiskyTld || hasScamKeyword -> LinkVerdict.SUSPICIOUS
            else -> LinkVerdict.SAFE_OR_UNKNOWN
        }
    }
}
