package com.infiguard.app.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.infiguard.app.consensus.CommunityNameResolver
import com.infiguard.app.crypto.ReportCrypto
import com.infiguard.app.crypto.SignedSpamReport
import com.infiguard.app.data.CommunityTagEntity
import com.infiguard.app.data.LocalDb
import com.infiguard.app.profile.ProfileNameSync
import com.infiguard.app.profile.SignedCallerName
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.Collections
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class NostrRelaySyncWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        syncNow(applicationContext, forceFullSync = false)
        return Result.success()
    }

    companion object {
        private val relays = listOf(
            "wss://relay.damus.io",
            "wss://nos.lol",
            "wss://relay.nostr.band",
            "wss://relay.primal.net"
        )
        private val client = OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .build()

        suspend fun syncNow(context: Context, forceFullSync: Boolean = false, targetNumberHash: String? = null): Int {
            LocalDb.init(context.applicationContext)
            val nowSec = System.currentTimeMillis() / 1000L
            val lastSyncSec = LocalDb.getLastSyncTimestamp()
            val sinceSec = if (forceFullSync || lastSyncSec <= 0L) 0L else maxOf(0L, lastSyncSec - 3600L)

            val outboxItems = LocalDb.getOutboxItems()
            val signedOutboxEvents = outboxItems.map { item ->
                NostrEventSigner.wrapPayloadToNostrEvent(context.applicationContext, item.eventJson, nowSec)
            }

            var anyAccepted = false
            var totalReceived = 0
            for (relayUrl in relays) {
                val (accepted, received) = syncWithRelay(relayUrl, sinceSec, signedOutboxEvents, nowSec, targetNumberHash)
                if (accepted) anyAccepted = true
                totalReceived += received
            }

            if (outboxItems.isNotEmpty() && anyAccepted) {
                LocalDb.deleteOutboxByIds(outboxItems.map { it.id })
            }

            LocalDb.pruneExpiredReports(nowSec - 180L * 86_400L)
            LocalDb.rebuildPrefixGate()
            LocalDb.setLastSyncTimestamp(nowSec)
            return totalReceived
        }

        private suspend fun syncWithRelay(
            relayUrl: String,
            sinceSec: Long,
            signedOutboxEvents: List<String>,
            nowSec: Long,
            targetNumberHash: String? = null
        ): Pair<Boolean, Int> {
            val done = CompletableDeferred<Unit>()
            val collected = Collections.synchronizedList(mutableListOf<JSONObject>())
            val anyOk = AtomicBoolean(false)
            val eoseSeen = AtomicBoolean(false)
            var okCount = 0

            val ws = client.newWebSocket(Request.Builder().url(relayUrl).build(), object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    signedOutboxEvents.forEach { webSocket.send("""["EVENT",$it]""") }
                    if (!targetNumberHash.isNullOrBlank()) {
                        val targetFilter = JSONObject().apply {
                            put("kinds", JSONArray(listOf(30078)))
                            put("#t", JSONArray(listOf("infiguard-v1")))
                            put("#d", JSONArray(listOf(targetNumberHash)))
                            put("limit", 50)
                        }
                        webSocket.send("""["REQ","zs-target",$targetFilter]""")
                    }
                    val filter = JSONObject().apply {
                        put("kinds", JSONArray(listOf(30078)))
                        put("#t", JSONArray(listOf("infiguard-v1")))
                        if (sinceSec > 0L) put("since", sinceSec)
                        put("limit", 500)
                    }
                    webSocket.send("""["REQ","zs-sync",$filter]""")
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    val arr = runCatching { JSONArray(text) }.getOrNull() ?: return
                    when (arr.optString(0)) {
                        "OK" -> {
                            if (arr.optBoolean(2, false)) anyOk.set(true)
                            okCount++
                            if (eoseSeen.get() && okCount >= signedOutboxEvents.size) {
                                webSocket.close(1000, "Synced")
                                done.complete(Unit)
                            }
                        }
                        "EVENT" -> arr.optJSONObject(2)?.let { collected.add(it) }
                        "EOSE" -> {
                            eoseSeen.set(true)
                            if (signedOutboxEvents.isEmpty() || okCount >= signedOutboxEvents.size) {
                                webSocket.close(1000, "Synced")
                                done.complete(Unit)
                            }
                        }
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    done.complete(Unit)
                }
            })

            withTimeoutOrNull(8_000L) { done.await() }
            ws.cancel()

            var processed = 0
            for (event in collected) {
                if (handleIncomingEvent(event, nowSec)) processed++
            }
            return (anyOk.get() || signedOutboxEvents.isEmpty()) to processed
        }

        private suspend fun handleIncomingEvent(event: JSONObject, nowSec: Long): Boolean {
            val content = runCatching { JSONObject(event.optString("content")) }.getOrNull() ?: return false
            return when (content.optString("type")) {
                "spam" -> {
                    val report = SignedSpamReport(
                        content.optString("hash"), content.optString("cat"), content.optLong("ts"),
                        content.optString("pk"), content.optLong("nonce"), content.optString("sig")
                    )
                    if (report.numberHash.isNotEmpty() && ReportCrypto.verifyReport(report, nowSec)) {
                        LocalDb.insertVerifiedSpamReport(report, content.optInt("p20"))
                        true
                    } else false
                }
                "name" -> {
                    val nameClaim = SignedCallerName(
                        content.optString("hash"), content.optString("name"), content.optString("email", ""),
                        content.optLong("seq"), content.optLong("ts"), content.optString("pk"),
                        content.optLong("nonce"), content.optString("sig")
                    )
                    if (nameClaim.numberHash.isEmpty()) return false
                    val existing = LocalDb.getExistingNameMeta(nameClaim.numberHash)
                    if (ProfileNameSync.shouldAcceptUpdate(nameClaim, existing?.ownerPubKey, existing?.seq, nowSec)) {
                        LocalDb.upsertSyncedCallerNameNow(nameClaim, content.optInt("p20"))
                        true
                    } else false
                }
                "tag" -> {
                    val hash = content.optString("hash")
                    val label = CommunityNameResolver.cleanContactLabel(content.optString("label")) ?: return false
                    val pk = content.optString("pk")
                    if (hash.isEmpty() || pk.isEmpty()) return false
                    LocalDb.insertCommunityTagLocal(
                        CommunityTagEntity(hash, pk, label, content.optInt("p20"), 0.8, content.optLong("ts", nowSec))
                    )
                    true
                }
                else -> false
            }
        }
    }
}
