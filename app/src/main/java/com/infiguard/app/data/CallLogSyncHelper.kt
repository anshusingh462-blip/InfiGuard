package com.infiguard.app.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CallLog
import androidx.core.content.ContextCompat
import com.infiguard.app.crypto.NumberHasher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object CallLogSyncHelper {
    suspend fun loadMergedCallLog(context: Context): List<CallHistoryEntity> = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val screened = runCatching { LocalDb.getRecentScreenedCalls() }.getOrDefault(emptyList())
        val hasPerm = ContextCompat.checkSelfPermission(appCtx, Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED
        if (!hasPerm) return@withContext screened

        val deviceCalls = mutableListOf<CallHistoryEntity>()
        runCatching {
            appCtx.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                arrayOf(
                    CallLog.Calls.NUMBER,
                    CallLog.Calls.CACHED_NAME,
                    CallLog.Calls.TYPE,
                    CallLog.Calls.DATE
                ),
                null,
                null,
                "${CallLog.Calls.DATE} DESC"
            )?.use { cursor ->
                val numIdx = cursor.getColumnIndex(CallLog.Calls.NUMBER)
                val nameIdx = cursor.getColumnIndex(CallLog.Calls.CACHED_NAME)
                val typeIdx = cursor.getColumnIndex(CallLog.Calls.TYPE)
                val dateIdx = cursor.getColumnIndex(CallLog.Calls.DATE)

                var count = 0
                while (cursor.moveToNext() && count < 300) {
                    val rawNum = if (numIdx >= 0) cursor.getString(numIdx) else null
                    if (rawNum.isNullOrBlank()) continue
                    val e164 = NumberHasher.normalizeToE164(rawNum) ?: rawNum.trim()
                    val cachedName = if (nameIdx >= 0) cursor.getString(nameIdx)?.takeIf { it.isNotBlank() } else null
                    val callType = if (typeIdx >= 0) cursor.getInt(typeIdx) else CallLog.Calls.INCOMING_TYPE
                    val dateMs = if (dateIdx >= 0) cursor.getLong(dateIdx) else System.currentTimeMillis()
                    val tsSec = dateMs / 1000L

                    val verdictLabel = when (callType) {
                        CallLog.Calls.MISSED_TYPE -> "MISSED"
                        CallLog.Calls.OUTGOING_TYPE -> "OUTGOING"
                        CallLog.Calls.REJECTED_TYPE, CallLog.Calls.BLOCKED_TYPE -> "BLOCKED"
                        else -> "INCOMING"
                    }

                    deviceCalls += CallHistoryEntity(
                        phoneE164 = e164,
                        displayName = cachedName ?: "Unknown Caller",
                        verdict = verdictLabel,
                        reason = "Phone Call Log",
                        timestampSec = tsSec
                    )
                    count++
                }
            }
        }

        // Merge screened calls + device call log, deduplicating near-identical timestamps
        val seen = HashSet<String>(160)
        val merged = mutableListOf<CallHistoryEntity>()
        for (item in (screened + deviceCalls).sortedByDescending { it.timestampSec }) {
            val key = "${item.phoneE164}:${item.timestampSec / 60L}"
            if (seen.add(key)) merged += item
            if (merged.size >= 300) break
        }
        merged
    }
}
