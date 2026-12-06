package com.infiguard.app.crypto

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import android.util.Base64
import com.google.crypto.tink.subtle.Ed25519Sign
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

object KeyManager {
    private const val WRAP_ALIAS = "infiguard_ed25519_wrap_key"
    private const val PREFS = "ed25519_sealed_prefs"
    private const val KEY_SEALED_PRIV = "sealed_priv_32"
    private const val KEY_IV = "sealed_priv_iv"
    private const val KEY_PUB = "pub_32"

    private fun getOrCreateWrapKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(WRAP_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }

        fun spec(strongBox: Boolean) = KeyGenParameterSpec.Builder(
            WRAP_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setIsStrongBoxBacked(strongBox)
            .build()

        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        return try {
            kg.init(spec(true)); kg.generateKey()
        } catch (_: Exception) {
            kg.init(spec(false)); kg.generateKey()
        }
    }

    @Synchronized
    private fun ensureKeys(context: Context): Pair<ByteArray, ByteArray> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val wrapKey = getOrCreateWrapKey()
        val sealedB64 = prefs.getString(KEY_SEALED_PRIV, null)
        val ivB64 = prefs.getString(KEY_IV, null)
        val pubB64 = prefs.getString(KEY_PUB, null)

        if (sealedB64 != null && ivB64 != null && pubB64 != null) {
            val recovered = runCatching {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, wrapKey, GCMParameterSpec(128, Base64.decode(ivB64, Base64.NO_WRAP)))
                val priv = cipher.doFinal(Base64.decode(sealedB64, Base64.NO_WRAP))
                priv to Base64.decode(pubB64, Base64.NO_WRAP)
            }.getOrNull()
            if (recovered != null) return recovered
            prefs.edit().clear().commit()
        }

        val kp = Ed25519Sign.KeyPair.newKeyPair()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, wrapKey)
        val sealed = cipher.doFinal(kp.privateKey)

        prefs.edit()
            .putString(KEY_SEALED_PRIV, Base64.encodeToString(sealed, Base64.NO_WRAP))
            .putString(KEY_IV, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .putString(KEY_PUB, Base64.encodeToString(kp.publicKey, Base64.NO_WRAP))
            .commit()

        return kp.privateKey to kp.publicKey
    }

    fun getPrivateKey(context: Context): ByteArray = ensureKeys(context).first
    @Synchronized
    fun wipeIdentityKey(context: Context) {
        runCatching {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().commit()
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (ks.containsAlias(WRAP_ALIAS)) ks.deleteEntry(WRAP_ALIAS)
        }
    }

    fun getPubKeyHex(context: Context): String =
        ensureKeys(context).second.joinToString("") { "%02x".format(it) }
}
