package com.infiguard.app.crypto

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import android.util.Base64
import net.zetetic.database.sqlcipher.SQLiteConnection
import net.zetetic.database.sqlcipher.SQLiteDatabaseHook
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

    private fun getOrCreateMasterKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }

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
        } catch (_: StrongBoxUnavailableException) {
            kg.init(buildSpec(false))
            kg.generateKey()
        }
    }

    fun getSqlCipherFactory(context: Context): SupportOpenHelperFactory {
        System.loadLibrary("sqlcipher")
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val masterKey = getOrCreateMasterKey()

        val rawPassphrase: ByteArray = if (prefs.contains(PREF_WRAPPED_KEY)) {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val iv = Base64.decode(prefs.getString(PREF_IV, ""), Base64.NO_WRAP)
            cipher.init(Cipher.DECRYPT_MODE, masterKey, GCMParameterSpec(128, iv))
            cipher.doFinal(Base64.decode(prefs.getString(PREF_WRAPPED_KEY, ""), Base64.NO_WRAP))
        } else {
            val freshKey = ByteArray(32).also { SecureRandom().nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, masterKey)
            val saved = prefs.edit()
                .putString(PREF_WRAPPED_KEY, Base64.encodeToString(cipher.doFinal(freshKey), Base64.NO_WRAP))
                .putString(PREF_IV, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
                .commit()
            check(saved) { "Failed to persist wrapped SQLCipher key" }
            freshKey
        }

        val wipeHook = object : SQLiteDatabaseHook {
            override fun preKey(connection: SQLiteConnection?) = Unit
            override fun postKey(connection: SQLiteConnection?) {
                rawPassphrase.fill(0)
            }
        }
        return SupportOpenHelperFactory(rawPassphrase, wipeHook, false)
    }
}
