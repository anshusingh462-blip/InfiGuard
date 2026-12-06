package com.infiguard.app.crypto

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

object KeystoreDbKeyManager {
    private const val KEY_ALIAS = "infiguard_db_master_key"
    private const val PREFS_NAME = "secure_db_prefs"
    private const val PREF_WRAPPED_KEY = "wrapped_key"
    private const val PREF_IV = "wrapped_iv"

    private fun getOrCreateMasterKey(forceRecreate: Boolean = false): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (forceRecreate) {
            runCatching { if (ks.containsAlias(KEY_ALIAS)) ks.deleteEntry(KEY_ALIAS) }
        } else {
            val existing = runCatching {
                (ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey
            }.getOrNull()
            if (existing != null) return existing
        }

        fun buildSpec(useStrongBox: Boolean) = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setIsStrongBoxBacked(useStrongBox)
            .build()

        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        return try {
            kg.init(buildSpec(true))
            kg.generateKey()
        } catch (_: Exception) {
            kg.init(buildSpec(false))
            kg.generateKey()
        }
    }

    @Synchronized
    fun resetKey(context: Context) {
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .clear()
                .commit()
        }
        runCatching {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (ks.containsAlias(KEY_ALIAS)) ks.deleteEntry(KEY_ALIAS)
        }
    }

    @Synchronized
    fun getSqlCipherFactory(context: Context): SupportOpenHelperFactory {
        System.loadLibrary("sqlcipher")
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        var masterKey = getOrCreateMasterKey()

        val existingPass = if (prefs.contains(PREF_WRAPPED_KEY)) {
            runCatching {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                val iv = Base64.decode(prefs.getString(PREF_IV, ""), Base64.NO_WRAP)
                cipher.init(Cipher.DECRYPT_MODE, masterKey, GCMParameterSpec(128, iv))
                val decoded = cipher.doFinal(Base64.decode(prefs.getString(PREF_WRAPPED_KEY, ""), Base64.NO_WRAP))
                decoded.takeIf { it.size == 32 }
            }.getOrNull()
        } else null

        val rawPassphrase: ByteArray = existingPass ?: run {
            if (prefs.contains(PREF_WRAPPED_KEY)) {
                resetKey(appCtx)
                masterKey = getOrCreateMasterKey(forceRecreate = true)
            }
            val freshKey = ByteArray(32).also { SecureRandom().nextBytes(it) }
            val (sealedBytes, ivBytes) = runCatching {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, masterKey)
                cipher.doFinal(freshKey) to cipher.iv
            }.getOrElse {
                masterKey = getOrCreateMasterKey(forceRecreate = true)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, masterKey)
                cipher.doFinal(freshKey) to cipher.iv
            }
            val saved = prefs.edit()
                .putString(PREF_WRAPPED_KEY, Base64.encodeToString(sealedBytes, Base64.NO_WRAP))
                .putString(PREF_IV, Base64.encodeToString(ivBytes, Base64.NO_WRAP))
                .commit()
            check(saved) { "Failed to persist wrapped SQLCipher key" }
            freshKey
        }

        // SupportOpenHelperFactory reuses this array for pooled WAL connections; do not zero it in postKey
        return SupportOpenHelperFactory(rawPassphrase)
    }
}
