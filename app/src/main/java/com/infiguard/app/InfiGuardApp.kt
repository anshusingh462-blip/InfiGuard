package com.infiguard.app

import android.app.Application
import androidx.work.*
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.RequestConfiguration
import com.infiguard.app.crypto.NumberHasher
import com.infiguard.app.data.LocalDb
import com.infiguard.app.fast.ContactAllowlistCache
import com.infiguard.app.sync.NostrRelaySyncWorker
import kotlinx.coroutines.*
import java.io.File
import java.util.concurrent.TimeUnit

class InfiGuardApp : Application() {
    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        saveCrashLog(throwable)
    }
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)

    override fun onCreate() {
        super.onCreate()

        val prevHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            saveCrashLog(throwable)
            prevHandler?.uncaughtException(thread, throwable)
        }

        // MobileAds MUST initialize on the Main Thread
        runCatching {
            MobileAds.setRequestConfiguration(
                RequestConfiguration.Builder().setTestDeviceIds(listOf("EMULATOR")).build()
            )
            MobileAds.initialize(this) {}
        }

        runCatching { NumberHasher.configureForDevice(applicationContext) }

        appScope.launch {
            runCatching {
                LocalDb.init(applicationContext)
                LocalDb.rebuildBlockIndex()
                LocalDb.rebuildPrefixGate()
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

    private fun saveCrashLog(t: Throwable) {
        runCatching {
            val dir = getExternalFilesDir(null) ?: filesDir
            File(dir, "last_crash.txt").writeText(t.stackTraceToString())
        }
    }
}
