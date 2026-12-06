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
        return PhoneNumberUtils.formatNumberToE164(rawNumber.trim(), countryIso)
    }

    suspend fun hashE164(rawNumber: String, countryIso: String = "IN"): String? = withContext(Dispatchers.Default) {
        val e164 = normalizeToE164(rawNumber, countryIso) ?: return@withContext null
        hashCache.get(e164)?.let { return@withContext it }

        val result = argon2.hash(
            mode = Argon2Mode.ARGON2_ID,
            password = e164.toByteArray(Charsets.UTF_8),
            salt = PROTOCOL_SALT,
            tCostInIterations = 2,
            mCostInKibibytes = memoryCostKib,
            parallelism = 1,
            hashLengthInBytes = 32
        )
        val hex = result.rawHashAsHexadecimal()
        hashCache.put(e164, hex)
        hex
    }
}
