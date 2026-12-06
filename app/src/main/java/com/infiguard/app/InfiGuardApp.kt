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
import java.util.concurrent.TimeUnit

class InfiGuardApp : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        NumberHasher.configureForDevice(applicationContext)
        appScope.launch {
            LocalDb.init(applicationContext)
            LocalDb.rebuildBlockIndex()
            LocalDb.rebuildPrefixGate()
            ContactAllowlistCache.refreshAsync(applicationContext)
            ContactAllowlistCache.registerObserver(applicationContext)

            MobileAds.initialize(this@InfiGuardApp) {}
            MobileAds.setRequestConfiguration(
                RequestConfiguration.Builder().setTestDeviceIds(listOf("EMULATOR")).build()
            )
        }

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
