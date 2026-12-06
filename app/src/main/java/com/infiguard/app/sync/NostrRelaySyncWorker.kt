package com.infiguard.app.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.infiguard.app.crypto.ReportCrypto
import com.infiguard.app.crypto.SignedSpamReport
import com.infiguard.app.data.LocalDb
import com.infiguard.app.profile.PeerVouchManager
import com.infiguard.app.profile.ProfileNameSync
import com.infiguard.app.profile.SignedCallerName
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.Collections
import java.util.concurrent.TimeUnit

class NostrRelaySyncWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    private val relays = listOf("wss://relay.damus.io", "wss://nos.lol", "wss://relay.nostr.band")
    private val client = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).build()

    override suspend fun doWork(): Result {
        val nowSec = System.currentTimeMillis() / 1000L
        val lastSyncSec = LocalDb.getLastSyncTimestamp()
        val outboxEvents = LocalDb.drainOutboxEvents()

        for (relayUrl in relays) syncWithRelay(relayUrl, lastSyncSec, outboxEvents, nowSec)

        LocalDb.pruneExpiredReports(nowSec - 180L * 86_400L)
        LocalDb.rebuildPrefixGate()
        LocalDb.setLastSyncTimestamp(nowSec)
        return Result.success()
    }

    private suspend fun syncWithRelay(relayUrl: String, sinceSec: Long, outboxJsonEvents: List<String>, nowSec: Long) {
        val done = CompletableDeferred<Unit>()
        val collected = Collections.synchronizedList(mutableListOf<JSONObject>())

        val ws = client.newWebSocket(Request.Builder().url(relayUrl).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                outboxJsonEvents.forEach { webSocket.send("""["EVENT",$it]""") }
                val filter = JSONObject().apply {
                    put("kinds", JSONArray(listOf(30078)))
                    put("#t", JSONArray(listOf("infiguard-v1")))
                    put("since", sinceSec)
                    put("limit", 200)
                }
                webSocket.send("""["REQ","zs-sync",$filter]""")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val arr = runCatching { JSONArray(text) }.getOrNull() ?: return
                when (arr.optString(0)) {
                    "EVENT" -> arr.optJSONObject(2)?.let { collected.add(it) }
                    "EOSE" -> { webSocket.close(1000, "Synced"); done.complete(Unit) }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                done.complete(Unit)
            }
        })
        withTimeoutOrNull(8_000L) { done.await() }
        ws.cancel()

        for (event in collected) {
            handleIncomingEvent(event, nowSec)
        }
    }

    private suspend fun handleIncomingEvent(event: JSONObject, nowSec: Long) {
        val content = runCatching { JSONObject(event.optString("content")) }.getOrNull() ?: return
        when (content.optString("type")) {
            "spam" -> {
                val report = SignedSpamReport(
                    content.getString("hash"), content.getString("cat"), content.getLong("ts"),
                    content.getString("pk"), content.getLong("nonce"), content.getString("sig")
                )
                if (ReportCrypto.verifyReport(report, nowSec)) LocalDb.insertVerifiedSpamReport(report, content.optInt("p20"))
            }
            "vouch" -> {
                if (PeerVouchManager.verifyVouchPayload(content, nowSec)) {
                    // Valid peer attestation received over decentralized relay
                }
            }
            "name" -> {
                val nameClaim = SignedCallerName(
                    content.getString("hash"), content.getString("name"), content.getLong("seq"),
                    content.getLong("ts"), content.getString("pk"), content.getLong("nonce"), content.getString("sig")
                )
                val existing = LocalDb.getExistingNameMeta(nameClaim.numberHash)
                if (ProfileNameSync.shouldAcceptUpdate(nameClaim, existing?.ownerPubKey, existing?.seq, nowSec)) {
                    LocalDb.upsertSyncedCallerName(nameClaim, content.optInt("p20"))
                }
            }
        }
    }
}
