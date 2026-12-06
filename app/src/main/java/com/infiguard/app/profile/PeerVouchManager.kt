package com.infiguard.app.profile

import android.content.Context
import com.google.crypto.tink.subtle.Ed25519Sign
import com.google.crypto.tink.subtle.Ed25519Verify
import com.infiguard.app.crypto.KeyManager
import com.infiguard.app.crypto.NumberHasher
import com.infiguard.app.crypto.ReportCrypto
import com.infiguard.app.data.LocalDb
import com.infiguard.app.fast.FastPrefixGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.nio.ByteBuffer
import java.security.MessageDigest

object PeerVouchManager {
    private const val POW_BITS = 18

    suspend fun buildMyVouchShareCode(context: Context, phoneE164: String): String? {
        val hash = NumberHasher.hashE164(phoneE164) ?: return null
        val p20 = FastPrefixGate().prefix20(phoneE164)
        val pk = KeyManager.getPubKeyHex(context)
        return "infiguard://vouch?hash=$hash&p20=$p20&pk=$pk"
    }

    suspend fun vouchForPeerUri(context: Context, vouchUri: String): Boolean = withContext(Dispatchers.Default) {
        if (!FeatureFlags.ENABLE_PEER_VOUCHING) return@withContext false
        if (!vouchUri.startsWith("infiguard://vouch?")) return@withContext false

        val params = vouchUri.substringAfter("?").split("&").associate {
            val parts = it.split("=")
            (parts.getOrNull(0) ?: "") to (parts.getOrNull(1) ?: "")
        }
        val targetHash = params["hash"]?.takeIf { it.length == 64 } ?: return@withContext false
        val targetPk = params["pk"]?.takeIf { it.length == 64 } ?: return@withContext false
        val p20 = params["p20"]?.toIntOrNull() ?: return@withContext false

        val myPk = KeyManager.getPubKeyHex(context)
        val myPriv = KeyManager.getPrivateKey(context)
        val nowSec = System.currentTimeMillis() / 1000L
        val prefix = "vouch|$targetHash|$targetPk|$nowSec|$myPk|".toByteArray(Charsets.UTF_8)

        val digest = MessageDigest.getInstance("SHA-256")
        val nonceBuf = ByteBuffer.allocate(8)
        var nonce = 0L
        while (true) {
            digest.reset()
            digest.update(prefix)
            nonceBuf.clear()
            nonceBuf.putLong(nonce)
            digest.update(nonceBuf.array())
            if (ReportCrypto.hasLeadingZeroBits(digest.digest(), POW_BITS)) break
            nonce++
        }

        val canonical = prefix + nonceBuf.array()
        val sigHex = Ed25519Sign(myPriv).sign(canonical).joinToString("") { "%02x".format(it) }

        val json = JSONObject().apply {
            put("type", "vouch")
            put("hash", targetHash)
            put("target_pk", targetPk)
            put("p20", p20)
            put("ts", nowSec)
            put("pk", myPk)
            put("nonce", nonce)
            put("sig", sigHex)
        }.toString()

        LocalDb.enqueueOutboxJson(json, nowSec)
        true
    }

    fun verifyVouchPayload(content: JSONObject, nowSec: Long): Boolean {
        val ts = content.optLong("ts")
        if (ts > nowSec + 300) return false
        val targetHash = content.optString("hash")
        val targetPk = content.optString("target_pk")
        val voucherPk = content.optString("pk")
        val nonce = content.optLong("nonce")
        val sigHex = content.optString("sig")
        if (targetHash.isEmpty() || targetPk.isEmpty() || voucherPk.isEmpty() || sigHex.isEmpty()) return false

        val prefix = "vouch|$targetHash|$targetPk|$ts|$voucherPk|".toByteArray(Charsets.UTF_8)
        val canonical = prefix + ByteBuffer.allocate(8).putLong(nonce).array()
        val powHash = MessageDigest.getInstance("SHA-256").digest(canonical)
        if (!ReportCrypto.hasLeadingZeroBits(powHash, POW_BITS)) return false

        return try {
            val pub = voucherPk.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            val sig = sigHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            Ed25519Verify(pub).verify(sig, canonical)
            true
        } catch (_: Exception) {
            false
        }
    }
}
