package com.infiguard.app.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.infiguard.app.consensus.CommunityNameResolver
import com.infiguard.app.crypto.ReportCrypto
import com.infiguard.app.crypto.SignedSpamReport
import com.infiguard.app.data.CommunityTagEntity
import com.infiguard.app.crypto.NumberHasher
import com.infiguard.app.data.LocalDb
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import androidx.core.app.NotificationCompat
import com.infiguard.app.R
import com.infiguard.app.overlay.CallerOverlayManager
import com.infiguard.app.security.FamilyGuardianMesh
import com.infiguard.app.profile.ProfileNameSync
import com.infiguard.app.profile.SignedCallerName
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Persistent 0-RTT WebSocket pool for Nostr relays.
 * Eliminates TCP + TLS 1.3 + WebSocket handshake latency on remote user searches.
 */

object IncomingBeaconCache {
    private data class BeaconEntry(val name: String, val reason: String, val receivedAtMs: Long)
    private val cache = ConcurrentHashMap<String, BeaconEntry>()

    fun put(callerHash: String, name: String, reason: String) {
        if (callerHash.isNotEmpty() && name.isNotEmpty()) {
            cache[callerHash] = BeaconEntry(name, reason, System.currentTimeMillis())
        }
    }

    fun clear() { cache.clear() }

    fun getFresh(callerHash: String): Pair<String, String>? {
        val e = cache[callerHash] ?: return null
        if (System.currentTimeMillis() - e.receivedAtMs > 120_000L) {
            cache.remove(callerHash)
            return null
        }
        return e.name to e.reason
    }
}

object NostrRelayPool {
    val relays = listOf(
        "wss://relay.damus.io",
        "wss://nos.lol",
        "wss://relay.nostr.band",
        "wss://relay.primal.net"
    )

    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS) // Required for persistent WebSockets
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private class RelayConn(val url: String) {
        @Volatile var ws: WebSocket? = null
        @Volatile var isOpen: Boolean = false
        val pendingSubs = ConcurrentHashMap<String, SubSink>()
    }

    class SubSink(
        val onEvent: (JSONObject) -> Unit,
        val onEose: () -> Unit
    )

    private val pool = ConcurrentHashMap<String, RelayConn>()

    fun warmUp() {
        for (url in relays) {
            val conn = pool.getOrPut(url) { RelayConn(url) }
            if (conn.ws == null) {
                connect(conn)
            }
        }
    }

    @Synchronized
    private fun connect(conn: RelayConn) {
        if (conn.ws != null) return
        val ws = client.newWebSocket(Request.Builder().url(conn.url).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                conn.isOpen = true
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val arr = runCatching { JSONArray(text) }.getOrNull() ?: return
                val type = arr.optString(0)
                val subId = arr.optString(1)
                when (type) {
                    "EVENT" -> arr.optJSONObject(2)?.let { ev -> conn.pendingSubs[subId]?.onEvent?.invoke(ev) }
                    "EOSE" -> conn.pendingSubs.remove(subId)?.onEose?.invoke()
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                conn.isOpen = false
                conn.ws = null
                conn.pendingSubs.values.forEach { it.onEose() }
                conn.pendingSubs.clear()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                conn.isOpen = false
                conn.ws = null
                conn.pendingSubs.values.forEach { it.onEose() }
                conn.pendingSubs.clear()
            }
        })
        conn.ws = ws
    }


    @Volatile private var activeBeaconSubId: String? = null

    /**
     * Subscribes to real-time incoming InfiGuard call beacons (#t=infiguard-call, #d=ownPhoneHash)
     * so User B's pop-up appears 1-3 seconds BEFORE the cellular call arrives.
     */
    fun subscribeIncomingBeacons(context: Context) {
        CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                LocalDb.init(context.applicationContext)
                val ownE164 = LocalDb.getProfile()?.phoneE164 ?: return@launch
                val ownHash = NumberHasher.hashE164(ownE164) ?: return@launch
                warmUp()
                val subId = "in-beacon-$ownHash".take(20)
                if (activeBeaconSubId == subId) return@launch
                activeBeaconSubId = subId

                val nowSec = System.currentTimeMillis() / 1000L
                val filter = JSONObject().apply {
                    put("kinds", JSONArray(listOf(30078)))
                    put("#t", JSONArray(listOf("infiguard-call")))
                    put("#d", JSONArray(listOf(ownHash)))
                    put("since", nowSec - 30L)
                }
                sendQuery(
                    subId = subId,
                    filter = filter,
                    sink = SubSink(
                        onEvent = { ev ->
                            val c = runCatching { JSONObject(ev.optString("content")) }.getOrNull() ?: return@SubSink
                            if (c.optString("type") == "call_beacon") {
                                val ts = c.optLong("ts", 0L)
                                if (System.currentTimeMillis() / 1000L - ts <= 90L) {
                                    val cHash = c.optString("callerHash")
                                    val name = ProfileNameSync.sanitizeName(c.optString("name"))
                                    val comp = c.optString("company").takeIf { it.isNotBlank() }
                                    val reason = if (comp != null) "Incoming InfiGuard Call • $comp" else "Incoming InfiGuard Call"
                                    if (name.isNotEmpty()) {
                                        IncomingBeaconCache.put(cHash, name, reason)
                                        CallerOverlayManager.show(
                                            context.applicationContext,
                                            "Incoming Call",
                                            name,
                                            false,
                                            reason
                                        )
                                    }
                                }
                            }
                        },
                        onEose = {}
                    )
                )
            }
        }
    }


    @Volatile private var activeGuardianSubId: String? = null

    fun subscribeGuardianAlerts(context: Context) {
        CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                val ownId = FamilyGuardianMesh.getOwnGuardianId(context.applicationContext)
                warmUp()
                val subId = "in-guard-$ownId".take(20)
                if (activeGuardianSubId == subId) return@launch
                activeGuardianSubId = subId

                val nowSec = System.currentTimeMillis() / 1000L
                val filter = JSONObject().apply {
                    put("kinds", JSONArray(listOf(30078)))
                    put("#t", JSONArray(listOf("infiguard-guardian")))
                    put("#d", JSONArray(listOf(ownId)))
                    put("since", nowSec - 86_400L)
                }
                sendQuery(
                    subId = subId,
                    filter = filter,
                    sink = SubSink(
                        onEvent = { ev ->
                            val c = runCatching { JSONObject(ev.optString("content")) }.getOrNull() ?: return@SubSink
                            if (c.optString("type") == "guardian_alert") {
                                val alert = FamilyGuardianMesh.decryptAlert(context.applicationContext, c.optString("ct")) ?: return@SubSink
                                val nm = context.applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                                val chId = "infiguard_guardian_alerts"
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                    nm.createNotificationChannel(
                                        NotificationChannel(chId, "Family Guardian Alerts", NotificationManager.IMPORTANCE_HIGH)
                                    )
                                }
                                val notif = NotificationCompat.Builder(context.applicationContext, chId)
                                    .setSmallIcon(R.mipmap.ic_launcher)
                                    .setContentTitle("Family Guardian Alert: ${alert.parentName}")
                                    .setContentText("Blocked ${alert.maskedNumber} • ${alert.reason}")
                                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                                    .setAutoCancel(true)
                                    .build()
                                nm.notify((alert.timestampSec % 10000L).toInt() + 2000, notif)
                            }
                        },
                        onEose = {}
                    )
                )
            }
        }
    }

    fun broadcastEvent(signedNostrEventJson: String) {
        warmUp()
        val frame = """["EVENT",$signedNostrEventJson]"""
        for (url in relays) {
            val conn = pool[url]
            val ws = conn?.ws
            if (ws != null && conn.isOpen) {
                ws.send(frame)
            } else {
                client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        webSocket.send(frame)
                    }
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        val arr = runCatching { JSONArray(text) }.getOrNull() ?: return
                        if (arr.optString(0) == "OK") webSocket.close(1000, "Sent")
                    }
                })
            }
        }
    }

    fun sendQuery(subId: String, filter: JSONObject, sink: SubSink): List<() -> Unit> {
        warmUp()
        val reqFrame = """["REQ","$subId",$filter]"""
        val closeFrame = """["CLOSE","$subId"]"""
        val cleanups = mutableListOf<() -> Unit>()

        for (url in relays) {
            val conn = pool[url] ?: continue
            val ws = conn.ws
            if (ws != null && conn.isOpen) {
                conn.pendingSubs[subId] = sink
                if (!ws.send(reqFrame)) {
                    conn.pendingSubs.remove(subId)
                    sink.onEose()
                } else {
                    cleanups += {
                        conn.pendingSubs.remove(subId)
                        runCatching { ws.send(closeFrame) }
                    }
                }
            } else {
                // Fallback one-shot socket if this relay is still connecting
                val oneShot = client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        webSocket.send(reqFrame)
                    }
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        val arr = runCatching { JSONArray(text) }.getOrNull() ?: return
                        when (arr.optString(0)) {
                            "EVENT" -> arr.optJSONObject(2)?.let { sink.onEvent(it) }
                            "EOSE" -> {
                                webSocket.send(closeFrame)
                                webSocket.close(1000, "Done")
                                sink.onEose()
                            }
                        }
                    }
                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        sink.onEose()
                    }
                })
                cleanups += { runCatching { oneShot.cancel() } }
            }
        }
        return cleanups
    }
}

class NostrRelaySyncWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        syncNow(applicationContext, forceFullSync = false)
        return Result.success()
    }

    companion object {
        private val relays = NostrRelayPool.relays
        private val client = OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .build()

        /**
         * 0-RTT Pooled Streaming First-Hit Race:
         * Sends targeted #d query over already-open TLS WebSockets simultaneously.
         * Exits within 120ms of the FIRST matching event (or as soon as 2 relays EOSE).
         */
        suspend fun fastSearch(context: Context, targetNumberHash: String): Int = coroutineScope {
            LocalDb.init(context.applicationContext)
            val nowSec = System.currentTimeMillis() / 1000L
            val subId = "zf-" + UUID.randomUUID().toString().take(8)
            val filter = JSONObject().apply {
                put("kinds", JSONArray(listOf(30078)))
                put("#t", JSONArray(listOf("infiguard-v1")))
                put("#d", JSONArray(listOf(targetNumberHash)))
                put("limit", 25)
            }

            val collected = Collections.synchronizedList(mutableListOf<JSONObject>())
            val signal = Channel<Boolean>(Channel.UNLIMITED) // true = event, false = eose

            val cleanups = NostrRelayPool.sendQuery(
                subId = subId,
                filter = filter,
                sink = NostrRelayPool.SubSink(
                    onEvent = { ev ->
                        collected.add(ev)
                        signal.trySend(true)
                    },
                    onEose = {
                        signal.trySend(false)
                    }
                )
            )

            withTimeoutOrNull(1_800L) {
                var eoseCount = 0
                var hitSeen = false
                while (eoseCount < relays.size) {
                    val isEvent = signal.receive()
                    if (isEvent) {
                        if (!hitSeen) {
                            hitSeen = true
                            // Brief 120ms merge window for sibling relay tags, then return immediately
                            withTimeoutOrNull(120L) {
                                while (eoseCount < relays.size) {
                                    if (!signal.receive()) eoseCount++
                                }
                            }
                            break
                        }
                    } else {
                        eoseCount++
                        if (eoseCount >= 2 && (hitSeen || eoseCount >= relays.size)) break
                    }
                }
            }
            cleanups.forEach { it() }

            var processed = 0
            for (event in collected.toList()) {
                if (handleIncomingEvent(event, nowSec)) processed++
            }
            processed
        }


        /**
         * Ultra-fast pre-ring lookup: races direct caller-to-callee InfiGuard beacon (#t=infiguard-call)
         * AND global directory (#t=infiguard-v1, #d=callerHash) in parallel over 0-RTT WebSockets.
         * Returns as soon as the 1st matching event arrives (typically 120-350ms, capped at timeoutMs).
         */
        suspend fun fastCallLookup(
            context: Context,
            callerHash: String,
            ownPhoneHash: String?,
            timeoutMs: Long = 1_400L
        ): Pair<String?, String?> = coroutineScope {
            LocalDb.init(context.applicationContext)
            val nowSec = System.currentTimeMillis() / 1000L
            val subDir = "zc-" + UUID.randomUUID().toString().take(8)
            val subBeacon = "zb-" + UUID.randomUUID().toString().take(8)

            val dirFilter = JSONObject().apply {
                put("kinds", JSONArray(listOf(30078)))
                put("#t", JSONArray(listOf("infiguard-v1")))
                put("#d", JSONArray(listOf(callerHash)))
                put("limit", 15)
            }

            val collected = Collections.synchronizedList(mutableListOf<JSONObject>())
            val firstMatchSignal = CompletableDeferred<Unit>()
            val cleanups = mutableListOf<() -> Unit>()

            val sink = NostrRelayPool.SubSink(
                onEvent = { ev ->
                    collected.add(ev)
                    val c = runCatching { JSONObject(ev.optString("content")) }.getOrNull()
                    val t = c?.optString("type")
                    if (t == "name" || t == "tag" || t == "call_beacon") {
                        firstMatchSignal.complete(Unit)
                    }
                },
                onEose = {}
            )

            cleanups += NostrRelayPool.sendQuery(subDir, dirFilter, sink)
            if (!ownPhoneHash.isNullOrBlank()) {
                val beaconFilter = JSONObject().apply {
                    put("kinds", JSONArray(listOf(30078)))
                    put("#t", JSONArray(listOf("infiguard-call")))
                    put("#d", JSONArray(listOf(ownPhoneHash)))
                    put("since", nowSec - 90L)
                    put("limit", 5)
                }
                cleanups += NostrRelayPool.sendQuery(subBeacon, beaconFilter, sink)
            }

            withTimeoutOrNull(timeoutMs) {
                firstMatchSignal.await()
                delay(60L) // tiny window for any higher-priority profile name arriving alongside tag
            }
            cleanups.forEach { it() }

            var beaconName: String? = null
            var beaconInfo: String? = null
            for (event in collected.toList()) {
                val content = runCatching { JSONObject(event.optString("content")) }.getOrNull() ?: continue
                if (content.optString("type") == "call_beacon" && content.optString("callerHash") == callerHash) {
                    val n = ProfileNameSync.sanitizeName(content.optString("name"))
                    if (n.isNotEmpty()) {
                        beaconName = n
                        val comp = content.optString("company").takeIf { it.isNotBlank() }
                        beaconInfo = if (comp != null) "Direct InfiGuard Caller • $comp" else "Direct InfiGuard Caller"
                    }
                } else {
                    handleIncomingEvent(event, nowSec)
                }
            }
            beaconName to beaconInfo
        }

        suspend fun syncNow(context: Context, forceFullSync: Boolean = false, targetNumberHash: String? = null): Int = coroutineScope {
            LocalDb.init(context.applicationContext)
            val nowSec = System.currentTimeMillis() / 1000L
            val lastSyncSec = LocalDb.getLastSyncTimestamp()
            val sinceSec = if (forceFullSync || lastSyncSec <= 0L) 0L else maxOf(0L, lastSyncSec - 3600L)

            val outboxItems = LocalDb.getOutboxItems()
            val signedOutboxEvents = outboxItems.map { item ->
                NostrEventSigner.wrapPayloadToNostrEvent(context.applicationContext, item.eventJson, nowSec)
            }

            val results = relays.map { relayUrl ->
                async(Dispatchers.IO) {
                    syncWithRelay(relayUrl, sinceSec, signedOutboxEvents, nowSec, targetNumberHash)
                }
            }.awaitAll()

            val anyAccepted = results.any { it.first }
            val totalReceived = results.sumOf { it.second }

            if (outboxItems.isNotEmpty() && anyAccepted) {
                LocalDb.deleteOutboxByIds(outboxItems.map { it.id })
            }

            LocalDb.pruneExpiredReports(nowSec - 90L * 86_400L)
            LocalDb.rebuildPrefixGate()
            LocalDb.compressVaultLight()
            LocalDb.setLastSyncTimestamp(nowSec)
            totalReceived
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
                    if (signedOutboxEvents.isNotEmpty()) {
                        CoroutineScope(Dispatchers.IO).launch {
                            for (ev in signedOutboxEvents) {
                                webSocket.send("""["EVENT",$ev]""")
                                delay(35L)
                            }
                        }
                    }
                    if (!targetNumberHash.isNullOrBlank()) {
                        val targetFilter = JSONObject().apply {
                            put("kinds", JSONArray(listOf(30078)))
                            put("#t", JSONArray(listOf("infiguard-v1")))
                            put("#d", JSONArray(listOf(targetNumberHash)))
                            put("limit", 25)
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

            val timeoutMs = if (signedOutboxEvents.size > 20) 18_000L else 6_000L
            withTimeoutOrNull(timeoutMs) { done.await() }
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
