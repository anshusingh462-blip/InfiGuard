package com.infiguard.app.crypto

import android.app.ActivityManager
import android.content.Context
import android.telephony.PhoneNumberUtils
import android.util.LruCache
import com.lambdapioneer.argon2kt.Argon2Kt
import com.lambdapioneer.argon2kt.Argon2Mode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

object NumberHasher {
    private val argon2 = Argon2Kt()
    private val PROTOCOL_SALT = "InfiGuard-E164-v1".toByteArray(Charsets.UTF_8)
    @Volatile private var memoryCostKib = 4096
    private var hashCache = LruCache<String, String>(400)

    fun configureForDevice(context: Context) {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        if (am.isLowRamDevice) {
            memoryCostKib = 2048 // 2 MiB on low-RAM devices to prevent OOM
            hashCache = LruCache(150)
        }
    }

    fun normalizeToE164(rawNumber: String, countryIso: String = Locale.getDefault().country.ifEmpty { "IN" }): String? {
        val cleaned = rawNumber.trim().replace(Regex("[\\s\\-().]"), "")
        if (cleaned.isEmpty()) return null

        // Already has '+' prefix (e.g. +91... or international) -> do NOT double-add +91
        if (cleaned.startsWith("+")) {
            val digits = cleaned.drop(1).filter { it.isDigit() }
            if (cleaned.startsWith("+91") && digits.length == 12) return "+$digits"
            return PhoneNumberUtils.formatNumberToE164(cleaned, countryIso) ?: if (digits.length >= 7) "+$digits" else null
        }

        val digits = cleaned.filter { it.isDigit() }
        // Indian 10-digit mobile (6/7/8/9...) -> auto-add +91
        if (digits.length == 10 && digits[0] in '6'..'9') {
            return "+91$digits"
        }
        // Indian 11-digit with leading 0 (09876543210) -> +919876543210
        if (digits.length == 11 && digits[0] == '0' && digits[1] in '6'..'9') {
            return "+91${digits.drop(1)}"
        }
        // Indian 12-digit starting with 91 without '+' (919876543210) -> +919876543210
        if (digits.length == 12 && digits.startsWith("91") && digits[2] in '6'..'9') {
            return "+$digits"
        }
        return PhoneNumberUtils.formatNumberToE164(cleaned, countryIso)
    }

    suspend fun hashE164(rawNumber: String, countryIso: String = "IN"): String? = withContext(Dispatchers.Default) {
        val e164 = normalizeToE164(rawNumber, countryIso) ?: return@withContext null
        hashCache.get(e164)?.let { return@withContext it }

        val result = argon2.hash(
            mode = Argon2Mode.ARGON2_ID,
            password = e164.toByteArray(Charsets.UTF_8),
            salt = PROTOCOL_SALT,
            tCostInIterations = 2,
            mCostInKibibyte = memoryCostKib,
            parallelism = 1,
            hashLengthInBytes = 32
        )
        val hex = result.rawHashAsHexadecimal()
        hashCache.put(e164, hex)
        hex
    }
}
