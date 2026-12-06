package com.infiguard.app.crypto

import android.content.Context
import android.util.Base64
import com.google.crypto.tink.subtle.Ed25519Sign

object KeyManager {
    private const val PREFS = "ed25519_identity_prefs"
    private const val KEY_PRIV = "priv_32"
    private const val KEY_PUB = "pub_32"

    @Synchronized
    private fun ensureKeys(context: Context): Pair<ByteArray, ByteArray> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val privB64 = prefs.getString(KEY_PRIV, null)
        val pubB64 = prefs.getString(KEY_PUB, null)
        if (privB64 != null && pubB64 != null) {
            return Base64.decode(privB64, Base64.NO_WRAP) to Base64.decode(pubB64, Base64.NO_WRAP)
        }
        val kp = Ed25519Sign.KeyPair.newKeyPair()
        prefs.edit()
            .putString(KEY_PRIV, Base64.encodeToString(kp.privateKey, Base64.NO_WRAP))
            .putString(KEY_PUB, Base64.encodeToString(kp.publicKey, Base64.NO_WRAP))
            .commit()
        return kp.privateKey to kp.publicKey
    }

    fun getPrivateKey(context: Context): ByteArray = ensureKeys(context).first
    fun getPubKeyHex(context: Context): String =
        ensureKeys(context).second.joinToString("") { "%02x".format(it) }
}
