package com.infiguard.app.data

import android.content.Context
import android.net.Uri
import android.util.Base64
import com.lambdapioneer.argon2kt.Argon2Kt
import com.lambdapioneer.argon2kt.Argon2Mode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

object EncryptedBackupManager {
    private val argon2 = Argon2Kt()

    private fun deriveAesKey(passphrase: String, salt: ByteArray): SecretKeySpec {
        val res = argon2.hash(
            mode = Argon2Mode.ARGON2_ID,
            password = passphrase.toByteArray(Charsets.UTF_8),
            salt = salt,
            tCostInIterations = 2,
            mCostInKibibyte = 4096,
            parallelism = 1,
            hashLengthInBytes = 32
        )
        return SecretKeySpec(res.rawHashAsByteArray(), "AES")
    }

    suspend fun exportToUri(context: Context, uri: Uri, passphrase: String): Boolean = withContext(Dispatchers.IO) {
        if (passphrase.length < 4) return@withContext false
        runCatching {
            LocalDb.init(context.applicationContext)
            val json = LocalDb.exportPersonalVaultJson()
            val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
            val key = deriveAesKey(passphrase, salt)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val ct = cipher.doFinal(json.toByteArray(Charsets.UTF_8))

            val envelope = JSONObject().apply {
                put("v", 1)
                put("salt", Base64.encodeToString(salt, Base64.NO_WRAP))
                put("iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
                put("ct", Base64.encodeToString(ct, Base64.NO_WRAP))
            }.toString()

            context.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(envelope.toByteArray(Charsets.UTF_8))
            } ?: return@withContext false
            true
        }.getOrDefault(false)
    }

    suspend fun importFromUri(context: Context, uri: Uri, passphrase: String): Int = withContext(Dispatchers.IO) {
        if (passphrase.length < 4) return@withContext -1
        runCatching {
            LocalDb.init(context.applicationContext)
            val raw = context.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
                ?: return@withContext -1
            val env = JSONObject(raw)
            val salt = Base64.decode(env.getString("salt"), Base64.NO_WRAP)
            val iv = Base64.decode(env.getString("iv"), Base64.NO_WRAP)
            val ct = Base64.decode(env.getString("ct"), Base64.NO_WRAP)
            val key = deriveAesKey(passphrase, salt)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            val plain = String(cipher.doFinal(ct), Charsets.UTF_8)
            LocalDb.importPersonalVaultJson(plain)
        }.getOrDefault(-1)
    }
}
