package com.infiguard.app

import android.app.Application
import android.content.Context
import androidx.work.*
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.RequestConfiguration
import com.infiguard.app.crypto.KeyManager
import com.infiguard.app.crypto.KeystoreDbKeyManager
import com.infiguard.app.crypto.NumberHasher
import com.infiguard.app.data.LocalDb
import com.infiguard.app.fast.ContactAllowlistCache
import com.infiguard.app.sync.NostrRelayPool
import com.infiguard.app.sync.NostrRelaySyncWorker
import kotlinx.coroutines.*
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

class InfiGuardApp : Application() {
    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        saveCrashLog(throwable)
    }
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)

    override fun onCreate() {
        super.onCreate()
        enforceCleanInstallSlate()
        LocalDb.setAppContext(applicationContext)

        val prevHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            saveCrashLog(throwable)
            prevHandler?.uncaughtException(thread, throwable)
        }

        runCatching {
            MobileAds.setRequestConfiguration(
                RequestConfiguration.Builder().setTestDeviceIds(listOf("EMULATOR")).build()
            )
            MobileAds.initialize(this) {}
        }

        runCatching { NumberHasher.configureForDevice(applicationContext) }

        appScope.launch {
            runCatching { NostrRelayPool.warmUp() }
            runCatching {
                LocalDb.init(applicationContext)
                LocalDb.rebuildBlockIndex()
                LocalDb.rebuildWhitelistIndex()
                LocalDb.rebuildPrefixGate()
                NostrRelayPool.subscribeIncomingBeacons(applicationContext)
                NostrRelayPool.subscribeGuardianAlerts(applicationContext)
            }.onFailure { saveCrashLog(it) }

            runCatching {
                ContactAllowlistCache.refreshAsync(applicationContext)
                ContactAllowlistCache.registerObserver(applicationContext)
            }
        }

        runCatching {
            val syncRequest = PeriodicWorkRequestBuilder<NostrRelaySyncWorker>(6, TimeUnit.HOURS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .setRequiresBatteryNotLow(true)
                        .setRequiresStorageNotLow(true)
                        .build()
                )
                .build()

            WorkManager.getInstance(this).enqueueUniquePeriodicWork(
                "infiguard_nostr_sync", ExistingPeriodicWorkPolicy.KEEP, syncRequest
            )
        }
    }

    /**
     * Guarantees 100% clean slate after uninstall + reinstall even if OEM or Google Backup
     * restored old SharedPreferences/DB files from an earlier installation.
     */
    private fun enforceCleanInstallSlate() {
        runCatching {
            val markerFile = File(noBackupFilesDir, "install_epoch.id")
            val prefs = getSharedPreferences("infiguard_epoch_prefs", Context.MODE_PRIVATE)
            val savedEpoch = prefs.getString("epoch_id", null)
            val fileEpoch = if (markerFile.exists()) markerFile.readText().trim() else null

            if (fileEpoch == null || fileEpoch != savedEpoch) {
                // Fresh install or restored backup mismatch -> wipe everything cleanly
                getDatabasePath("infiguard_vault.db").delete()
                getDatabasePath("infiguard_vault.db-wal").delete()
                getDatabasePath("infiguard_vault.db-shm").delete()
                getDatabasePath("infiguard_vault.db-journal").delete()
                KeystoreDbKeyManager.resetKey(applicationContext)
                listOf("secure_db_prefs", "ed25519_sealed_prefs", "infiguard_sync_prefs", "infiguard_prefs", "infiguard_guardian_prefs")
                    .forEach { getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit() }
                KeyManager.wipeIdentityKey(applicationContext)

                val freshEpoch = UUID.randomUUID().toString()
                markerFile.writeText(freshEpoch)
                prefs.edit().putString("epoch_id", freshEpoch).commit()
            }
        }
    }

    private fun saveCrashLog(t: Throwable) {
        runCatching {
            File(filesDir, "last_crash.txt").writeText(t.stackTraceToString())
        }
    }
}
