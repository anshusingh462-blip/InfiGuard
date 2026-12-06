package com.infiguard.app.profile

import android.content.Context
import android.provider.ContactsContract
import com.google.crypto.tink.subtle.Ed25519Sign
import com.infiguard.app.crypto.KeyManager
import com.infiguard.app.crypto.NumberHasher
import com.infiguard.app.crypto.ReportCrypto
import com.infiguard.app.data.LocalDb
import com.infiguard.app.data.PendingApprovalEntity
import com.infiguard.app.fast.FastPrefixGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.nio.ByteBuffer
import java.security.MessageDigest

data class VerifiedContactItem(
    val displayName: String,
    val numberHash: String,
    val prefix20: Int
)

object ContactApprovalManager {
    private const val POW_BITS = 16

    suspend fun findVerifiedContacts(context: Context): List<VerifiedContactItem> = withContext(Dispatchers.IO) {
        val result = mutableListOf<VerifiedContactItem>()
        val gate = FastPrefixGate()
        val seen = HashSet<String>()

        runCatching {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.NORMALIZED_NUMBER,
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME_PRIMARY
                ),
                null, null, null
            )?.use { cursor ->
                val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NORMALIZED_NUMBER)
                val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME_PRIMARY)
                while (cursor.moveToNext() && result.size < 30) {
                    val e164 = cursor.getString(numIdx) ?: continue
                    val localName = cursor.getString(nameIdx) ?: continue
                    if (!LocalDb.prefixGate.mightExist(e164)) continue
                    val hash = NumberHasher.hashE164(e164) ?: continue
                    if (!seen.add(hash)) continue
                    // Contact is verified on InfiGuard if present in synced_caller_names
                    val synced = LocalDb.getSyncedCallerName(hash)
                    if (synced != null) {
                        result.add(VerifiedContactItem("$localName ($synced)", hash, gate.prefix20(e164)))
                    }
                }
            }
        }
        result
    }

    suspend fun sendApprovalRequest(
        context: Context,
        myPhoneE164: String,
        myDisplayName: String,
        targetContact: VerifiedContactItem
    ): Boolean = withContext(Dispatchers.Default) {
        val myHash = NumberHasher.hashE164(myPhoneE164) ?: return@withContext false
        val myPk = KeyManager.getPubKeyHex(context)
        val myPriv = KeyManager.getPrivateKey(context)
        val nowSec = System.currentTimeMillis() / 1000L
        val cleanName = ProfileNameSync.sanitizeName(myDisplayName).ifEmpty { "InfiGuard User" }

        val prefix = "vreq|$myHash|$myPk|${targetContact.numberHash}|$nowSec|".toByteArray(Charsets.UTF_8)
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
        val p20 = FastPrefixGate().prefix20(myPhoneE164)

        val json = JSONObject().apply {
            put("type", "vouch_req")
            put("from_hash", myHash)
            put("from_pk", myPk)
            put("from_name", cleanName)
            put("target_hash", targetContact.numberHash)
            put("p20", p20)
            put("ts", nowSec)
            put("nonce", nonce)
            put("sig", sigHex)
        }.toString()

        LocalDb.enqueueOutboxJson(json, nowSec)
        true
    }

    suspend fun approvePendingRequest(context: Context, req: PendingApprovalEntity): Boolean {
        val uri = "infiguard://vouch?hash=${req.fromHash}&p20=${req.prefix20}&pk=${req.fromPubkey}"
        val ok = PeerVouchManager.vouchForPeerUri(context, uri)
        if (ok) LocalDb.deletePendingApproval(req.fromPubkey)
        return ok
    }
}
