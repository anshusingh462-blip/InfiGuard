package com.infiguard.app.screening

object TelecomCircleLookup {
    private val INDIA_PREFIX_MAP = mapOf(
        "9810" to "Delhi NCR • Airtel", "9811" to "Delhi NCR • Vodafone Idea", "9818" to "Delhi NCR • Airtel",
        "9820" to "Mumbai • Vodafone Idea", "9821" to "Mumbai • MTNL/Vi", "9833" to "Mumbai • Vodafone Idea",
        "9840" to "Chennai • Airtel", "9845" to "Karnataka • Airtel", "9848" to "Andhra Pradesh • Airtel",
        "9849" to "Andhra Pradesh / Telangana • Airtel", "9866" to "Andhra Pradesh / Telangana • Airtel",
        "9885" to "Andhra Pradesh / Telangana • Vi", "9000" to "Andhra Pradesh / Telangana • Airtel",
        "9830" to "Kolkata • Vodafone Idea", "9831" to "Kolkata • Airtel",
        "9825" to "Gujarat • Vodafone Idea", "9879" to "Gujarat • Vodafone Idea",
        "9814" to "Punjab • Vodafone Idea", "9815" to "Punjab • Airtel",
        "9829" to "Rajasthan • Airtel", "9828" to "Rajasthan • Vodafone Idea",
        "9890" to "Maharashtra • Airtel", "9822" to "Maharashtra • Vodafone Idea",
        "9847" to "Kerala • Vodafone Idea", "9895" to "Kerala • Airtel",
        "9440" to "Andhra Pradesh • BSNL", "9441" to "Andhra Pradesh • BSNL", "9448" to "Karnataka • BSNL",
        "6000" to "Assam / NE • Jio", "7000" to "MP / CG • Jio", "8109" to "MP / CG • Airtel",
        "9100" to "Andhra Pradesh / Telangana • Jio", "7981" to "Andhra Pradesh / Telangana • Jio",
        "6300" to "Andhra Pradesh / Telangana • Jio", "9390" to "Andhra Pradesh / Telangana • Jio"
    )

    private val COUNTRY_MAP = mapOf(
        "+1" to "USA / Canada (International)",
        "+44" to "United Kingdom (International)",
        "+971" to "UAE (International)",
        "+65" to "Singapore (International)",
        "+61" to "Australia (International)",
        "+92" to "Pakistan (International)",
        "+880" to "Bangladesh (International)",
        "+977" to "Nepal (International)",
        "+94" to "Sri Lanka (International)",
        "+855" to "Cambodia (High Scam Risk International)"
    )

    fun lookup(e164: String): String {
        if (e164.startsWith("+91") && e164.length >= 7) {
            val local = e164.removePrefix("+91")
            if (local.startsWith("1600")) return "India • Official RBI/TRAI 1600 Banking"
            if (local.startsWith("1800") || local.startsWith("1860")) return "India • Official Toll-Free Helpline"
            val p4 = local.take(4)
            INDIA_PREFIX_MAP[p4]?.let { return it }
            return when (local.firstOrNull()) {
                '6' -> "India • Mobile (Reliance Jio / 4G-5G)"
                '7' -> "India • Mobile (Jio / Airtel / Vi)"
                '8' -> "India • Mobile (Airtel / Jio / Vi)"
                '9' -> "India • Mobile (Airtel / Vi / BSNL)"
                else -> "India • Landline / Service"
            }
        }
        COUNTRY_MAP.entries.firstOrNull { e164.startsWith(it.key) }?.let { return it.value }
        return if (e164.startsWith("+")) "International Caller" else "Local / Service Number"
    }

    fun isInternational(e164: String): Boolean = e164.startsWith("+") && !e164.startsWith("+91")
}
