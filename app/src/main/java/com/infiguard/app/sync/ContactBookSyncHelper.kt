package com.infiguard.app.sync

import android.content.Context
import android.provider.ContactsContract
import com.infiguard.app.consensus.CommunityNameResolver
import com.infiguard.app.crypto.KeyManager
import com.infiguard.app.crypto.NumberHasher
import com.infiguard.app.data.CommunityTagEntity
import com.infiguard.app.data.LocalDb
import com.infiguard.app.fast.FastPrefixGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

object ContactBookSyncHelper {
    suspend fun syncOptedInContactsToOutbox(context: Context): Int = withContext(Dispatchers.IO) {
        val pubHex = KeyManager.getPubKeyHex(context)
        val nowSec = System.currentTimeMillis() / 1000L
        var count = 0
        val seen = HashSet<String>(512)
        val gate = FastPrefixGate()

        runCatching {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.NORMALIZED_NUMBER,
                    ContactsContract.CommonDataKinds.Phone.NUMBER,
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME_PRIMARY
                ),
                null, null, null
            )?.use { cursor ->
                val normIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NORMALIZED_NUMBER)
                val rawIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME_PRIMARY)

                while (cursor.moveToNext() && count < 1000) {
                    val norm = if (normIdx >= 0) cursor.getString(normIdx) else null
                    val raw = if (rawIdx >= 0) cursor.getString(rawIdx) else null
                    val e164 = norm?.takeIf { it.isNotBlank() }
                        ?: raw?.let { NumberHasher.normalizeToE164(it) }
                        ?: continue
                    if (!seen.add(e164)) continue
                    val rawName = if (nameIdx >= 0) cursor.getString(nameIdx) else null
                    val cleanLabel = rawName?.let { CommunityNameResolver.cleanContactLabel(it) } ?: continue

                    val p20 = gate.prefix20(e164)
                    val hash = NumberHasher.hashE164(e164) ?: continue

                    LocalDb.insertCommunityTagLocal(
                        CommunityTagEntity(hash, pubHex, cleanLabel, p20, 1.0, nowSec)
                    )
                    val json = JSONObject().apply {
                        put("type", "tag")
                        put("hash", hash)
                        put("p20", p20)
                        put("label", cleanLabel)
                        put("ts", nowSec)
                        put("pk", pubHex)
                    }.toString()
                    LocalDb.enqueueOutboxJson(json, nowSec)
                    count++
                }
            }
        }
        count
    }
}
