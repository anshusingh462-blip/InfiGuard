package com.infiguard.app.overlay

import android.content.Context
import android.content.Intent
import com.infiguard.app.consensus.CommunityNameResolver
import com.infiguard.app.crypto.NumberHasher
import com.infiguard.app.data.CommunityTagEntity
import com.infiguard.app.data.LocalDb
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.infiguard.app.fast.FastPrefixGate
import com.infiguard.app.screening.CallerSearchEngine
import com.infiguard.app.sync.NostrRelaySyncWorker
import kotlinx.coroutines.*
import org.json.JSONObject

object AfterCallNameSuggester {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun submitSuggestedNameAsync(
        context: Context,
        e164: String,
        rawSuggestedName: String,
        pubKeyHex: String,
        privateKey32Bytes: ByteArray
    ) {
        val cleanName = CommunityNameResolver.cleanContactLabel(rawSuggestedName) ?: return
        scope.launch {
            if (!LocalDb.isMailAndSimVerified()) return@launch
            val prefix20 = FastPrefixGate().prefix20(e164)
            val numberHash = NumberHasher.hashE164(e164) ?: return@launch
            val nowSec = System.currentTimeMillis() / 1000L

            LocalDb.insertCommunityTagLocal(
                CommunityTagEntity(numberHash, pubKeyHex, cleanName, prefix20, 1.0, nowSec)
            )

            val payloadJson = JSONObject().apply {
                put("type", "tag")
                put("hash", numberHash)
                put("p20", prefix20)
                put("label", cleanName)
                put("ts", nowSec)
                put("pk", pubKeyHex)
            }.toString()
            CallerSearchEngine.invalidateHotCache(e164)
            LocalDb.enqueueOutboxJson(payloadJson, nowSec)
            WorkManager.getInstance(context.applicationContext).enqueue(OneTimeWorkRequestBuilder<NostrRelaySyncWorker>().build())
        }
    }

    fun launchCustomNameDialog(context: Context, e164: String, prefillName: String?) {
        val intent = Intent(context, SuggestNameDialogActivity::class.java).apply {
            putExtra("extra_e164", e164)
            putExtra("extra_prefill", prefillName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
