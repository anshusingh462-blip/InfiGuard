package com.infiguard.app.security

import android.content.Context
import android.net.Uri
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.tasks.await

data class ScreenshotScanResult(val riskLevel: OfflinePhishingGuard.LinkVerdict, val findings: List<String>)

object ScreenshotQrScamScanner {
    private val URL_REGEX = Regex("""https?://[^\s]+""", RegexOption.IGNORE_CASE)
    private val SCAM_PHRASES = listOf(
        // English
        "digital arrest", "cbi", "customs", "kyc expired", "account blocked", "anydesk", "quicksupport", "share otp",
        "electricity disconnect", "parcel seized", "refund qr",
        // Romanized Indian scam phrases
        "khata band", "kyc update", "otp bataye", "bijli bill", "sim band",
        // Hindi & Marathi (Devanagari)
        "खाता बंद", "ओटीपी", "डिजिटल अरेस्ट", "केवाईसी", "केवायसी", "बिजली बिल",
        // Telugu
        "కేవైసీ", "ఓటీపీ", "ఖాతా బ్లాక్",
        // Tamil
        "ஓடிபி", "கேஒய்சி", "வங்கி கணக்கு"
    )

    suspend fun scanImage(context: Context, imageUri: Uri): ScreenshotScanResult {
        val image = InputImage.fromFilePath(context, imageUri)
        val findings = mutableListOf<String>()
        var highestRisk = OfflinePhishingGuard.LinkVerdict.SAFE_OR_UNKNOWN

        val barcodes = BarcodeScanning.getClient().process(image).await()
        for (barcode in barcodes) {
            val raw = barcode.rawValue ?: continue
            if (raw.startsWith("upi://pay", ignoreCase = true)) {
                val upi = UpiQrVerifier.inspectUpiUri(raw)
                if (upi != null) {
                    val handleNote = if (upi.isKnownBankHandle) "Verified Bank PSP" else "Unverified PSP"
                    findings.add("UPI QR: Payee '${upi.payeeName}' (${upi.vpa}) • $handleNote")
                    if (upi.warning != null) {
                        findings.add("UPI Warning: ${upi.warning}")
                        highestRisk = OfflinePhishingGuard.LinkVerdict.HIGH_RISK_PHISHING
                    } else if (highestRisk.ordinal < OfflinePhishingGuard.LinkVerdict.SUSPICIOUS.ordinal) {
                        highestRisk = OfflinePhishingGuard.LinkVerdict.SUSPICIOUS
                    }
                } else {
                    findings.add("Payment QR detected: verify payee before entering UPI PIN.")
                    highestRisk = OfflinePhishingGuard.LinkVerdict.SUSPICIOUS
                }
            } else if (raw.startsWith("http", ignoreCase = true)) {
                val verdict = OfflinePhishingGuard.inspectUrl(raw)
                if (verdict.ordinal > highestRisk.ordinal) highestRisk = verdict
                if (verdict != OfflinePhishingGuard.LinkVerdict.SAFE_OR_UNKNOWN) findings.add("Suspicious QR link: $raw")
            }
        }

        val ocrText = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).process(image).await().text
        val lowerText = ocrText.lowercase()
        SCAM_PHRASES.filter { lowerText.contains(it) }.forEach { phrase ->
            findings.add("Detected common scam script: \"$phrase\"")
            highestRisk = OfflinePhishingGuard.LinkVerdict.HIGH_RISK_PHISHING
        }

        URL_REGEX.findAll(ocrText).forEach { match ->
            val verdict = OfflinePhishingGuard.inspectUrl(match.value)
            if (verdict.ordinal > highestRisk.ordinal) highestRisk = verdict
            if (verdict != OfflinePhishingGuard.LinkVerdict.SAFE_OR_UNKNOWN) findings.add("Risky link in screenshot: ${match.value}")
        }
        return ScreenshotScanResult(highestRisk, findings.distinct())
    }
}
