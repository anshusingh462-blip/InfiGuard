package com.infiguard.app.screening

/**
 * Hard-protected registry & Offline Trusted Business Shortcode Directory for
 * Government, Official Banking (TRAI 1600 / Toll-Free 1800), Utilities, Railways,
 * Airlines, and Emergency Services. Cannot be flagged, warned, or blocked.
 */
object ProtectedServicesRegistry {
    private val EMERGENCY_AND_ESSENTIAL = mapOf(
        "112" to "National Emergency (112)",
        "100" to "Police Helpline (100)",
        "101" to "Fire Service (101)",
        "102" to "Ambulance Service (102)",
        "104" to "Medical Helpline (104)",
        "108" to "Emergency Medical Service (108)",
        "139" to "Indian Railways / IRCTC Enquiry (139)",
        "181" to "Women Helpline (181)",
        "1070" to "Disaster Management (1070)",
        "1075" to "Health Ministry Helpline (1075)",
        "1077" to "District Emergency Helpline (1077)",
        "1091" to "Women Safety Helpline (1091)",
        "1098" to "Childline Helpline (1098)",
        "1906" to "LPG Gas Leakage Emergency (1906)",
        "1912" to "Electricity Utility Helpline (1912)",
        "1915" to "National Consumer Helpline (1915)",
        "1916" to "Water Supply Utility Service (1916)",
        "1930" to "National Cyber Crime Helpline (1930)",
        "1947" to "UIDAI Aadhaar Official Helpline (1947)",
        "14404" to "Consumer / Govt Helpline (14404)",
        "14440" to "Official UPI / NPCI Helpline (14440)",
        "155260" to "Cyber Fraud Financial Helpline (155260)",
        "911" to "Emergency Services (911)",
        "999" to "Emergency Services (999)"
    )

    private val VERIFIED_BUSINESS_TOLL_FREE = mapOf(
        "1800112211" to "State Bank of India (SBI Official)",
        "18004253800" to "State Bank of India (SBI Official)",
        "18002026161" to "HDFC Bank Official Support",
        "18001080" to "ICICI Bank Official Support",
        "18004195959" to "Axis Bank Official Support",
        "18002586161" to "RBI Banking Ombudsman Helpline",
        "1800114000" to "National Consumer Helpline (Govt)",
        "18001801407" to "Air India Official Support",
        "1800102124" to "IndiGo Airlines Official Support",
        "180011139" to "IRCTC Railway Official Support"
    )

    private fun stripCountryPrefix(raw: String): String {
        val digits = raw.filter { it.isDigit() }
        return if (digits.startsWith("91") && digits.length > 10) digits.drop(2) else digits
    }

    fun getProtectedLabel(rawOrE164: String): String? {
        val localDigits = stripCountryPrefix(rawOrE164)
        EMERGENCY_AND_ESSENTIAL[localDigits]?.let { return it }
        VERIFIED_BUSINESS_TOLL_FREE[localDigits]?.let { return it }

        if (localDigits.startsWith("1600") && localDigits.length >= 7) {
            return "Official Banking / Financial Service (1600)"
        }
        if ((localDigits.startsWith("1800") || localDigits.startsWith("1860")) && localDigits.length >= 8) {
            return "Official Govt / Banking Toll-Free Helpline"
        }
        return null
    }

    fun isProtectedNumber(rawOrE164: String): Boolean = getProtectedLabel(rawOrE164) != null
}
