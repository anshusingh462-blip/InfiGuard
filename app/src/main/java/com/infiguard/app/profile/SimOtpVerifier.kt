package com.infiguard.app.profile

import android.content.Context
import android.content.Intent
import android.net.Uri
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

object SimOtpVerifier {
    private const val OTP_TTL_SEC = 300L

    data class PendingOtpChallenge(val phoneE164: String, val otpCode: String, val expiresAtSec: Long)

    fun createChallenge(phoneE164: String, pubKeyHex: String, nowSec: Long): PendingOtpChallenge {
        val secret = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(secret, "HmacSHA256")) }
        val hash = mac.doFinal("$phoneE164|$pubKeyHex|$nowSec".toByteArray(Charsets.UTF_8))
        val rawInt = ByteBuffer.wrap(hash, 0, 4).int and 0x7FFFFFFF
        val code = (rawInt % 1_000_000).toString().padStart(6, '0')
        return PendingOtpChallenge(phoneE164, code, nowSec + OTP_TTL_SEC)
    }

    fun launchLoopbackSmsIntent(context: Context, challenge: PendingOtpChallenge) {
        val intent = Intent(Intent.ACTION_SENDTO).apply {
            data = Uri.parse("smsto:${challenge.phoneE164}")
            putExtra("sms_body", "InfiGuard verify code: ${challenge.otpCode}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    fun verifyCode(enteredCode: String, challenge: PendingOtpChallenge, nowSec: Long): Boolean {
        return nowSec <= challenge.expiresAtSec && enteredCode.trim() == challenge.otpCode
    }
}
