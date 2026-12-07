package com.infiguard.app.security

import android.net.Uri

data class UpiInspection(
    val vpa: String,
    val payeeName: String,
    val amount: String?,
    val isKnownBankHandle: Boolean,
    val warning: String?
)

object UpiQrVerifier {
    private val KNOWN_PSP_HANDLES = setOf(
        "oksbi", "okicici", "okhdfcbank", "okaxis",
        "ybl", "ibl", "axl", "paytm", "ptyes", "ptaxis", "ptsbi",
        "upi", "apl", "rapl", "fbl", "icici", "sbi", "hdfcbank", "axisbank",
        "kotak", "indus", "yesbank", "barodampay", "pnb", "cnrb", "aubank"
    )

    fun inspectUpiUri(rawUri: String): UpiInspection? {
        val uri = runCatching { Uri.parse(rawUri.trim()) }.getOrNull() ?: return null
        if (!uri.scheme.equals("upi", ignoreCase = true)) return null
        val pa = uri.getQueryParameter("pa")?.trim().orEmpty()
        val pn = uri.getQueryParameter("pn")?.trim().orEmpty().ifEmpty { "Unknown Payee" }
        val am = uri.getQueryParameter("am")?.trim()?.takeIf { it.isNotEmpty() }
        val mode = uri.getQueryParameter("mode")?.trim()
        val handle = pa.substringAfter("@", "").lowercase()
        val knownHandle = handle in KNOWN_PSP_HANDLES

        val warnings = mutableListOf<String>()
        if (pa.isEmpty() || !pa.contains("@")) warnings += "Missing/invalid VPA handle"
        else if (!knownHandle) warnings += "Unrecognized UPI handle '@$handle' — verify payee carefully"
        if (am != null) warnings += "Pre-filled amount ₹$am (UPI PIN always DEBITS money, never receives refunds)"
        if (mode == "01" || rawUri.contains("collect", ignoreCase = true)) warnings += "Collect/request flag detected"
        if (pn.any { it.code > 127 }) warnings += "Non-ASCII characters in payee name (possible spoofing)"

        return UpiInspection(
            vpa = pa,
            payeeName = pn,
            amount = am,
            isKnownBankHandle = knownHandle,
            warning = warnings.takeIf { it.isNotEmpty() }?.joinToString("; ")
        )
    }
}
