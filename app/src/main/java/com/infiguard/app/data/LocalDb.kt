package com.infiguard.app.data

import android.content.Context
import androidx.room.*
import androidx.sqlite.db.SupportSQLiteDatabase
import com.infiguard.app.consensus.ContactTagVote
import com.infiguard.app.consensus.PeerVote
import com.infiguard.app.crypto.KeystoreDbKeyManager
import com.infiguard.app.crypto.NumberHasher
import com.infiguard.app.crypto.SignedSpamReport
import com.infiguard.app.fast.FastNumberIndex
import com.infiguard.app.fast.FastPrefixGate
import com.infiguard.app.screening.CallerSearchEngine
import com.infiguard.app.screening.ProtectedServicesRegistry
import com.infiguard.app.security.FamilyGuardianMesh
import com.infiguard.app.profile.SignedCallerName
import kotlinx.coroutines.*

@Entity(tableName = "local_user_profile")
data class LocalProfileEntity(
    @PrimaryKey val id: Int = 1,
    val displayName: String,
    val phoneE164: String,
    val company: String?,
    val jobTitle: String?,
    val email: String?,
    val googleEmail: String?,
    val avatarLocalUri: String?,
    val boundSubId: Int?,
    val boundSlotIndex: Int?,
    val simFingerprint: String?,
    val isPhoneVerified: Boolean,
    val verifiedAt: Long?,
    val shareNamePublicly: Boolean,
    val updatedAt: Long
)

@Entity(tableName = "call_notes_local")
data class CallNoteEntity(
    @PrimaryKey val phoneE164: String,
    val note: String,
    val updatedAt: Long
)

@Entity(tableName = "local_whitelist")
data class LocalWhitelistEntity(
    @PrimaryKey val phoneE164: String,
    val packedE164: Long,
    val createdAt: Long
)

@Entity(tableName = "local_blocklist")
data class LocalBlockEntity(
    @PrimaryKey val numberHash: String,
    val packedE164: Long,
    val createdAt: Long
)

@Entity(
    tableName = "peer_reports",
    primaryKeys = ["numberHash", "peerPubkey"],
    indices = [Index("numberHash")]
)
data class PeerReportEntity(
    val numberHash: String,
    val peerPubkey: String,
    val category: String,
    val prefix20: Int,
    val trustWeight: Double,
    val reportedAt: Long
)

@Entity(tableName = "synced_caller_names")
data class SyncedCallerNameEntity(
    @PrimaryKey val numberHash: String,
    val displayName: String,
    val verifiedEmail: String?,
    val ownerPubkey: String,
    val prefix20: Int,
    val seq: Long,
    val updatedAt: Long
)

@Entity(
    tableName = "community_contact_tags",
    primaryKeys = ["numberHash", "peerPubkey"],
    indices = [Index("numberHash")]
)
data class CommunityTagEntity(
    val numberHash: String,
    val peerPubkey: String,
    val label: String,
    val prefix20: Int,
    val trustScore: Double,
    val updatedAt: Long
)

@Entity(tableName = "call_history_local")
data class CallHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val phoneE164: String,
    val displayName: String,
    val verdict: String,
    val reason: String,
    val timestampSec: Long
)

@Entity(tableName = "pending_approvals")
data class PendingApprovalEntity(
    @PrimaryKey val fromPubkey: String,
    val fromHash: String,
    val fromName: String,
    val prefix20: Int,
    val requestedAt: Long
)

@Entity(tableName = "sync_outbox")
data class SyncOutboxEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val eventJson: String,
    val createdAt: Long
)

data class NameMeta(val ownerPubKey: String, val seq: Long)
data class ScamCategoryStat(val category: String, val count: Int)
data class SpamStats(val screenedCount: Int, val blockedCount: Int, val scansCount: Int)
data class SyncedNameInfo(val displayName: String, val verifiedEmail: String?)

@Dao
interface InfiGuardDao {
    @Query("SELECT EXISTS(SELECT 1 FROM local_blocklist WHERE numberHash = :hash)")
    suspend fun isBlocked(hash: String): Boolean

    @Query("SELECT packedE164 FROM local_blocklist")
    suspend fun getAllBlockedPacked(): List<Long>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBlock(entity: LocalBlockEntity)

    @Query("SELECT reportedAt AS reportedAtSec, trustWeight AS peerTrustWeight FROM peer_reports WHERE numberHash = :hash")
    suspend fun getPeerVotes(hash: String): List<PeerVote>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertReport(entity: PeerReportEntity)

    @Query("DELETE FROM peer_reports WHERE reportedAt < :cutoffSec")
    suspend fun pruneReports(cutoffSec: Long)

    @Query("SELECT displayName FROM synced_caller_names WHERE LOWER(displayName) LIKE '%' || LOWER(:q) || '%' LIMIT 10")
    suspend fun searchSyncedNames(q: String): List<String>

    @Query("SELECT DISTINCT label FROM community_contact_tags WHERE LOWER(label) LIKE '%' || LOWER(:q) || '%' LIMIT 10")
    suspend fun searchCommunityLabels(q: String): List<String>

    @Query("SELECT displayName, verifiedEmail FROM synced_caller_names WHERE numberHash = :hash LIMIT 1")
    suspend fun getSyncedNameInfo(hash: String): SyncedNameInfo?

    @Query("SELECT ownerPubkey AS ownerPubKey, seq FROM synced_caller_names WHERE numberHash = :hash LIMIT 1")
    suspend fun getNameMeta(hash: String): NameMeta?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSyncedName(entity: SyncedCallerNameEntity)

    @Query("SELECT label, trustScore, updatedAt AS updatedAtSec FROM community_contact_tags WHERE numberHash = :hash")
    suspend fun getCommunityTags(hash: String): List<ContactTagVote>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCommunityTag(entity: CommunityTagEntity)

    @Query("SELECT DISTINCT prefix20 FROM peer_reports UNION SELECT DISTINCT prefix20 FROM synced_caller_names UNION SELECT DISTINCT prefix20 FROM community_contact_tags")
    suspend fun getAllPrefixes(): List<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveProfile(profile: LocalProfileEntity)

    @Query("SELECT * FROM local_user_profile WHERE id = 1 LIMIT 1")
    suspend fun getProfile(): LocalProfileEntity?

    @Query("UPDATE local_user_profile SET isPhoneVerified = 0, simFingerprint = NULL WHERE id = 1")
    suspend fun invalidateSimBinding()

    @Query("DELETE FROM local_user_profile")
    suspend fun clearProfile()

    @Insert
    suspend fun enqueueOutbox(item: SyncOutboxEntity)

    @Query("SELECT * FROM sync_outbox ORDER BY id ASC")
    suspend fun getOutbox(): List<SyncOutboxEntity>

    @Query("DELETE FROM sync_outbox WHERE id IN (:ids)")
    suspend fun deleteOutbox(ids: List<Long>)

    @Insert
    suspend fun insertCallHistory(item: CallHistoryEntity)

    @Query("SELECT * FROM call_history_local ORDER BY timestampSec DESC LIMIT 100")
    suspend fun getRecentCalls(): List<CallHistoryEntity>

    @Query("DELETE FROM call_history_local")
    suspend fun clearCallHistory()

    @Query("DELETE FROM call_history_local WHERE id NOT IN (SELECT id FROM call_history_local ORDER BY timestampSec DESC LIMIT 300)")
    suspend fun trimCallHistoryTo300()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPendingApproval(item: PendingApprovalEntity)

    @Query("SELECT * FROM pending_approvals ORDER BY requestedAt DESC")
    suspend fun getPendingApprovals(): List<PendingApprovalEntity>

    @Query("DELETE FROM pending_approvals WHERE fromPubkey = :pk")
    suspend fun deletePendingApproval(pk: String)


    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCallNote(item: CallNoteEntity)

    @Query("SELECT note FROM call_notes_local WHERE phoneE164 = :e164 LIMIT 1")
    suspend fun getCallNote(e164: String): String?

    @Query("DELETE FROM call_notes_local")
    suspend fun clearCallNotes()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertWhitelist(item: LocalWhitelistEntity)

    @Query("DELETE FROM local_whitelist WHERE phoneE164 = :e164")
    suspend fun deleteWhitelist(e164: String)

    @Query("SELECT packedE164 FROM local_whitelist")
    suspend fun getAllWhitelistPacked(): List<Long>

    @Query("SELECT * FROM local_whitelist")
    suspend fun getAllWhitelist(): List<LocalWhitelistEntity>

    @Query("SELECT * FROM call_notes_local")
    suspend fun getAllCallNotes(): List<CallNoteEntity>

    @Query("SELECT category, COUNT(*) AS count FROM peer_reports GROUP BY category ORDER BY count DESC LIMIT 5")
    suspend fun getTopScamCategories(): List<ScamCategoryStat>

    @Query("SELECT * FROM local_blocklist ORDER BY createdAt DESC")
    suspend fun getAllBlocks(): List<LocalBlockEntity>

    @Query("DELETE FROM local_blocklist WHERE packedE164 = :packed")
    suspend fun deleteBlockByPacked(packed: Long)

    @Query("DELETE FROM call_notes_local WHERE phoneE164 = :e164")
    suspend fun deleteCallNote(e164: String)

    @Query("SELECT COUNT(*) FROM call_history_local")
    suspend fun countScreenedCalls(): Int

    @Query("SELECT COUNT(*) FROM call_history_local WHERE verdict = 'AUTO_BLOCK' OR verdict = 'BLOCKED'")
    suspend fun countBlockedCalls(): Int

    @Query("DELETE FROM local_whitelist")
    suspend fun clearWhitelist()

    @Query("UPDATE local_user_profile SET isPhoneVerified = 1, verifiedAt = :nowSec WHERE id = 1")
    suspend fun markProfileVerified(nowSec: Long)
}

@Database(
    entities = [
        LocalProfileEntity::class, LocalBlockEntity::class, PeerReportEntity::class,
        SyncedCallerNameEntity::class, CommunityTagEntity::class, SyncOutboxEntity::class, CallHistoryEntity::class, PendingApprovalEntity::class,
        CallNoteEntity::class, LocalWhitelistEntity::class
    ],
    version = 6,
    exportSchema = false
)
abstract class InfiGuardDatabase : RoomDatabase() {
    abstract fun dao(): InfiGuardDao
}

object LocalDb {
    @Volatile private var db: InfiGuardDatabase? = null
    private var appContextRef: Context? = null
    @Volatile var prefixGate: FastPrefixGate = FastPrefixGate()
        private set
    @Volatile var localBlockIndex: LongArray = LongArray(0)
        private set
    @Volatile var localWhitelistIndex: LongArray = LongArray(0)
        private set
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun setAppContext(context: Context) {
        appContextRef = context.applicationContext
    }

    private fun wipeVaultFiles(appCtx: Context) {
        listOf(
            "infiguard_vault.db",
            "infiguard_vault.db-wal",
            "infiguard_vault.db-shm",
            "infiguard_vault.db-journal"
        ).forEach { name ->
            runCatching { appCtx.getDatabasePath(name).delete() }
        }
        KeystoreDbKeyManager.resetKey(appCtx)
    }

    fun init(context: Context) {
        if (db != null) return
        synchronized(this) {
            if (db != null) return
            val appCtx = context.applicationContext
            appContextRef = appCtx
            runCatching { appCtx.getDatabasePath("infiguard_vault.db").parentFile?.mkdirs() }

            fun openVault(): InfiGuardDatabase {
                val factory = KeystoreDbKeyManager.getSqlCipherFactory(appCtx)
                return Room.databaseBuilder(appCtx, InfiGuardDatabase::class.java, "infiguard_vault.db")
                    .openHelperFactory(factory)
                    .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
                    .fallbackToDestructiveMigration()
                    .addCallback(object : RoomDatabase.Callback() {
                        override fun onOpen(db: SupportSQLiteDatabase) {
                            // Use query() rather than execSQL() for PRAGMAs so sqlcipher-android never throws code 0
                            runCatching { db.query("PRAGMA synchronous=NORMAL;").close() }
                            runCatching { db.query("PRAGMA temp_store=MEMORY;").close() }
                            runCatching { db.query("PRAGMA wal_autocheckpoint=50;").close() }
                            runCatching { db.query("PRAGMA auto_vacuum=INCREMENTAL;").close() }
                        }
                    })
                    .build()
            }

            fun verifyWritable(candidate: InfiGuardDatabase) {
                val sqlDb = candidate.openHelper.writableDatabase
                sqlDb.query("SELECT count(*) FROM sqlite_schema").use { it.moveToFirst() }
            }

            var candidate = openVault()
            try {
                verifyWritable(candidate)
            } catch (_: Throwable) {
                runCatching { candidate.close() }
                wipeVaultFiles(appCtx)
                candidate = openVault()
                verifyWritable(candidate)
            }
            db = candidate
        }
    }

    private fun dao(): InfiGuardDao {
        val current = db ?: run {
            val ctx = checkNotNull(appContextRef) { "LocalDb.init() not called" }
            init(ctx)
            checkNotNull(db) { "LocalDb.init() failed" }
        }
        return current.dao()
    }

    suspend fun getProfile() = dao().getProfile()
    suspend fun saveProfile(profile: LocalProfileEntity) = dao().saveProfile(profile)
    suspend fun invalidateSimBinding() = dao().invalidateSimBinding()
    suspend fun clearLocalProfileAndInvalidateSim() {
        dao().clearProfile()
        dao().clearCallHistory()
        dao().clearCallNotes()
        dao().clearWhitelist()
        localBlockIndex = LongArray(0)
        localWhitelistIndex = LongArray(0)
    }

    suspend fun getCallNote(e164: String): String? = runCatching { dao().getCallNote(e164) }.getOrNull()

    suspend fun saveCallNote(e164: String, note: String) {
        val clean = note.trim().take(120)
        if (clean.isNotEmpty()) {
            dao().upsertCallNote(CallNoteEntity(e164, clean, System.currentTimeMillis() / 1000L))
            CallerSearchEngine.invalidateHotCache(e164)
        }
    }

    suspend fun isWhitelisted(e164: String): Boolean =
        FastNumberIndex.contains(localWhitelistIndex, FastNumberIndex.packE164ToLong(e164))

    suspend fun setWhitelisted(e164: String, allow: Boolean) {
        if (allow) {
            dao().insertWhitelist(LocalWhitelistEntity(e164, FastNumberIndex.packE164ToLong(e164), System.currentTimeMillis() / 1000L))
        } else {
            dao().deleteWhitelist(e164)
        }
        rebuildWhitelistIndex()
        CallerSearchEngine.invalidateHotCache(e164)
    }

    suspend fun rebuildWhitelistIndex() {
        localWhitelistIndex = dao().getAllWhitelistPacked().sorted().toLongArray()
    }

    fun getVaultSizeKb(context: Context): Long {
        val dbFile = context.applicationContext.getDatabasePath("infiguard_vault.db")
        val walFile = context.applicationContext.getDatabasePath("infiguard_vault.db-wal")
        val bytes = (if (dbFile.exists()) dbFile.length() else 0L) + (if (walFile.exists()) walFile.length() else 0L)
        return (bytes / 1024L).coerceAtLeast(1L)
    }

    suspend fun compressVaultLight() {
        runCatching {
            dao().trimCallHistoryTo300()
            val sqlDb = db?.openHelper?.writableDatabase ?: return
            sqlDb.query("PRAGMA wal_checkpoint(TRUNCATE);").close()
            sqlDb.query("PRAGMA incremental_vacuum(200);").close()
        }
    }

    suspend fun pruneExpiredCache() {
        val cutoff = (System.currentTimeMillis() / 1000L) - 90L * 86_400L
        pruneExpiredReports(cutoff)
        dao().trimCallHistoryTo300()
        rebuildPrefixGate()
        runCatching {
            val sqlDb = db?.openHelper?.writableDatabase ?: return
            sqlDb.query("PRAGMA wal_checkpoint(TRUNCATE);").close()
            sqlDb.execSQL("VACUUM;")
            sqlDb.query("PRAGMA wal_checkpoint(TRUNCATE);").close()
        }
    }

    suspend fun getBlockedNumbers(): List<String> =
        runCatching { dao().getAllBlocks().map { "+${it.packedE164}" } }.getOrDefault(emptyList())

    suspend fun unblockNumber(e164: String) {
        val packed = FastNumberIndex.packE164ToLong(e164)
        dao().deleteBlockByPacked(packed)
        rebuildBlockIndex()
        val hash = NumberHasher.hashE164(e164)
        if (hash != null && dao().getPeerVotes(hash).isNotEmpty()) {
            setWhitelisted(e164, true)
        }
        CallerSearchEngine.invalidateHotCache(e164)
    }

    suspend fun getAllWhitelistEntries(): List<String> =
        runCatching { dao().getAllWhitelist().map { it.phoneE164 } }.getOrDefault(emptyList())

    suspend fun getAllCallNoteEntries(): List<CallNoteEntity> =
        runCatching { dao().getAllCallNotes() }.getOrDefault(emptyList())

    suspend fun deleteCallNote(e164: String) {
        dao().deleteCallNote(e164)
        CallerSearchEngine.invalidateHotCache(e164)
    }

    fun incrementScanCounter(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences("infiguard_prefs", Context.MODE_PRIVATE)
        val curr = prefs.getInt("scam_scans_count", 0)
        prefs.edit().putInt("scam_scans_count", curr + 1).apply()
    }

    suspend fun getSpamStats(context: Context): SpamStats {
        val screened = runCatching { dao().countScreenedCalls() }.getOrDefault(0)
        val blockedHist = runCatching { dao().countBlockedCalls() }.getOrDefault(0)
        val blockedList = localBlockIndex.size
        val scans = context.applicationContext.getSharedPreferences("infiguard_prefs", Context.MODE_PRIVATE)
            .getInt("scam_scans_count", 0)
        return SpamStats(screened, maxOf(blockedHist, blockedList), scans)
    }

    suspend fun getTopScamWaves(): List<ScamCategoryStat> =
        runCatching { dao().getTopScamCategories() }.getOrDefault(emptyList())

    suspend fun exportPersonalVaultJson(): String {
        val obj = org.json.JSONObject()
        val blocks = org.json.JSONArray()
        dao().getAllBlocks().forEach { b ->
            blocks.put(org.json.JSONObject().apply {
                put("hash", b.numberHash); put("packed", b.packedE164); put("ts", b.createdAt)
            })
        }
        val vips = org.json.JSONArray()
        dao().getAllWhitelist().forEach { w ->
            vips.put(org.json.JSONObject().apply {
                put("e164", w.phoneE164); put("packed", w.packedE164); put("ts", w.createdAt)
            })
        }
        val notes = org.json.JSONArray()
        dao().getAllCallNotes().forEach { n ->
            notes.put(org.json.JSONObject().apply {
                put("e164", n.phoneE164); put("note", n.note); put("ts", n.updatedAt)
            })
        }
        obj.put("blocks", blocks)
        obj.put("vips", vips)
        obj.put("notes", notes)
        return obj.toString()
    }

    suspend fun importPersonalVaultJson(jsonStr: String): Int {
        val obj = org.json.JSONObject(jsonStr)
        var count = 0
        val blocks = obj.optJSONArray("blocks")
        if (blocks != null) {
            for (i in 0 until blocks.length()) {
                val b = blocks.getJSONObject(i)
                dao().insertBlock(LocalBlockEntity(b.getString("hash"), b.getLong("packed"), b.optLong("ts", 0L)))
                count++
            }
        }
        val vips = obj.optJSONArray("vips")
        if (vips != null) {
            for (i in 0 until vips.length()) {
                val w = vips.getJSONObject(i)
                dao().insertWhitelist(LocalWhitelistEntity(w.getString("e164"), w.getLong("packed"), w.optLong("ts", 0L)))
                count++
            }
        }
        val notes = obj.optJSONArray("notes")
        if (notes != null) {
            for (i in 0 until notes.length()) {
                val n = notes.getJSONObject(i)
                dao().upsertCallNote(CallNoteEntity(n.getString("e164"), n.getString("note"), n.optLong("ts", 0L)))
                count++
            }
        }
        rebuildBlockIndex()
        rebuildWhitelistIndex()
        CallerSearchEngine.invalidateHotCache()
        return count
    }
    suspend fun logScreenedCall(e164: String, name: String, verdict: String, reason: String) {
        dao().insertCallHistory(CallHistoryEntity(phoneE164 = e164, displayName = name, verdict = verdict, reason = reason, timestampSec = System.currentTimeMillis() / 1000L))
    }
    suspend fun getRecentScreenedCalls(): List<CallHistoryEntity> = runCatching { dao().getRecentCalls() }.getOrDefault(emptyList())
    suspend fun insertPendingApproval(item: PendingApprovalEntity) = dao().insertPendingApproval(item)
    suspend fun getPendingApprovals(): List<PendingApprovalEntity> = runCatching { dao().getPendingApprovals() }.getOrDefault(emptyList())
    suspend fun deletePendingApproval(fromPubkey: String) = dao().deletePendingApproval(fromPubkey)
    suspend fun markProfileVerified(nowSec: Long) = dao().markProfileVerified(nowSec)
    suspend fun getPeerVotes(hash: String) = dao().getPeerVotes(hash)
    suspend fun getSyncedCallerNameInfo(hash: String): SyncedNameInfo? = dao().getSyncedNameInfo(hash)
    suspend fun getSyncedCallerName(hash: String): String? = dao().getSyncedNameInfo(hash)?.displayName
    suspend fun isMailAndSimVerified(): Boolean {
        val p = runCatching { dao().getProfile() }.getOrNull() ?: return false
        return p.isPhoneVerified || !p.googleEmail.isNullOrBlank()
    }
    suspend fun getExistingNameMeta(hash: String) = dao().getNameMeta(hash)
    suspend fun getCommunityContactTags(hash: String) = dao().getCommunityTags(hash)
    suspend fun searchNames(query: String): List<String> = (dao().searchSyncedNames(query) + dao().searchCommunityLabels(query)).distinct()

    fun addLocalBlockAsync(e164: String) {
        if (ProtectedServicesRegistry.isProtectedNumber(e164)) return
        ioScope.launch {
            val hash = NumberHasher.hashE164(e164) ?: return@launch
            val packed = FastNumberIndex.packE164ToLong(e164)
            dao().insertBlock(LocalBlockEntity(hash, packed, System.currentTimeMillis() / 1000L))
            rebuildBlockIndex()
            CallerSearchEngine.invalidateHotCache(e164)
        }
    }

    suspend fun rebuildBlockIndex() {
        localBlockIndex = dao().getAllBlockedPacked().sorted().toLongArray()
    }

    suspend fun rebuildPrefixGate() {
        val gate = FastPrefixGate()
        dao().getAllPrefixes().forEach { gate.add(it) }
        prefixGate = gate
    }

    fun insertVerifiedSpamReport(report: SignedSpamReport, prefix20: Int) {
        ioScope.launch {
            dao().insertReport(
                PeerReportEntity(report.numberHash, report.pubKeyHex, report.category, prefix20, 0.5, report.timestampSec)
            )
        }
    }

    fun upsertSyncedCallerName(claim: SignedCallerName, prefix20: Int) {
        ioScope.launch {
            dao().upsertSyncedName(
                SyncedCallerNameEntity(claim.numberHash, claim.displayName, claim.verifiedEmail, claim.pubKeyHex, prefix20, claim.seq, claim.timestampSec)
            )
        }
    }

    suspend fun upsertSyncedCallerNameNow(claim: SignedCallerName, prefix20: Int) {
        prefixGate.add(prefix20)
        dao().upsertSyncedName(
            SyncedCallerNameEntity(claim.numberHash, claim.displayName, claim.verifiedEmail, claim.pubKeyHex, prefix20, claim.seq, claim.timestampSec)
        )
    }

    suspend fun insertCommunityTagLocal(entity: CommunityTagEntity) { prefixGate.add(entity.prefix20); dao().insertCommunityTag(entity) }
    suspend fun enqueueOutboxJson(json: String, nowSec: Long) = dao().enqueueOutbox(SyncOutboxEntity(eventJson = json, createdAt = nowSec))
    suspend fun pruneExpiredReports(cutoffSec: Long) = dao().pruneReports(cutoffSec)

    suspend fun getOutboxItems(): List<SyncOutboxEntity> = dao().getOutbox()

    suspend fun deleteOutboxByIds(ids: List<Long>) {
        if (ids.isNotEmpty()) dao().deleteOutbox(ids)
    }

    suspend fun drainOutboxEvents(): List<String> {
        val items = dao().getOutbox()
        if (items.isNotEmpty()) dao().deleteOutbox(items.map { it.id })
        return items.map { it.eventJson }
    }

    fun queueGuardianAlertAsync(context: Context, reason: String, e164: String) {
        ioScope.launch { FamilyGuardianMesh.sendEncryptedAlertAsync(context.applicationContext, reason, e164) }
    }

    fun getLastSyncTimestamp(): Long =
        appContextRef?.getSharedPreferences("infiguard_sync_prefs", Context.MODE_PRIVATE)?.getLong("last_sync", 0L) ?: 0L

    fun setLastSyncTimestamp(ts: Long) {
        appContextRef?.getSharedPreferences("infiguard_sync_prefs", Context.MODE_PRIVATE)
            ?.edit()?.putLong("last_sync", ts)?.apply()
    }
}
