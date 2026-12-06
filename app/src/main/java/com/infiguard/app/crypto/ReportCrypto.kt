package com.infiguard.app.crypto

import com.google.crypto.tink.subtle.Ed25519Sign
import com.google.crypto.tink.subtle.Ed25519Verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.security.MessageDigest

data class SignedSpamReport(
    val numberHash: String,
    val category: String,
    val timestampSec: Long,
    val pubKeyHex: String,
    val powNonce: Long,
    val signatureHex: String
)

object ReportCrypto {
    private const val POW_LEADING_ZERO_BITS = 20
    private const val MAX_FUTURE_DRIFT_SEC = 300L
    private const val MAX_REPORT_AGE_SEC = 180L * 86_400L

    fun hasLeadingZeroBits(hash: ByteArray, requiredBits: Int = POW_LEADING_ZERO_BITS): Boolean {
        if (requiredBits > hash.size * 8) return false
        var remaining = requiredBits
        for (b in hash) {
            val unsigned = b.toInt() and 0xFF
            if (remaining >= 8) {
                if (unsigned != 0) return false
                remaining -= 8
            } else {
                val mask = (0xFF shl (8 - remaining)) and 0xFF
                return (unsigned and mask) == 0
            }
        }
        return true
    }

    suspend fun createReport(
        numberHash: String,
        category: String,
        timestampSec: Long,
        pubKeyHex: String,
        privateKey32Bytes: ByteArray
    ): SignedSpamReport = withContext(Dispatchers.Default) {
        val prefix = "$numberHash|$category|$timestampSec|$pubKeyHex|".toByteArray(Charsets.UTF_8)
        val digest = MessageDigest.getInstance("SHA-256")
        val nonceBuf = ByteBuffer.allocate(8)
        var nonce = 0L

        while (true) {
            if ((nonce and 0xFFFFL) == 0L) ensureActive()
            digest.reset()
            digest.update(prefix)
            nonceBuf.clear()
            nonceBuf.putLong(nonce)
            digest.update(nonceBuf.array())
            if (hasLeadingZeroBits(digest.digest())) break
            nonce++
        }

        val canonical = prefix + nonceBuf.array()
        val sig = Ed25519Sign(privateKey32Bytes).sign(canonical)

        SignedSpamReport(
            numberHash = numberHash,
            category = category,
            timestampSec = timestampSec,
            pubKeyHex = pubKeyHex,
            powNonce = nonce,
            signatureHex = sig.joinToString("") { "%02x".format(it) }
        )
    }

    fun verifyReport(report: SignedSpamReport, nowSec: Long): Boolean {
        if (report.timestampSec > nowSec + MAX_FUTURE_DRIFT_SEC) return false
        if (nowSec - report.timestampSec > MAX_REPORT_AGE_SEC) return false

        val prefix = "${report.numberHash}|${report.category}|${report.timestampSec}|${report.pubKeyHex}|"
            .toByteArray(Charsets.UTF_8)
        val canonical = prefix + ByteBuffer.allocate(8).putLong(report.powNonce).array()

        val powHash = MessageDigest.getInstance("SHA-256").digest(canonical)
        if (!hasLeadingZeroBits(powHash)) return false

        return try {
            val pubBytes = report.pubKeyHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            val sigBytes = report.signatureHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            Ed25519Verify(pubBytes).verify(sigBytes, canonical)
            true
        } catch (_: Exception) {
            false
        }
    }
}
