package com.infiguard.app.ads

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.widget.Button
import android.widget.TextView
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.google.ads.mediation.admob.AdMobAdapter
import com.google.android.gms.ads.*
import com.google.android.gms.ads.interstitial.InterstitialAd
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback
import com.google.android.gms.ads.nativead.NativeAd
import com.google.android.gms.ads.nativead.NativeAdView
import com.google.android.gms.ads.rewarded.RewardedAd
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback

object PolicySafeAdsManager {
    // Official Google AdMob Test Unit IDs (safe for testing, replace on release)
    const val TEST_BANNER_ID = "ca-app-pub-1106635575392907/5455359154"
    const val TEST_INTERSTITIAL_ID = "ca-app-pub-1106635575392907/4425348510"
    const val TEST_REWARDED_ID = "ca-app-pub-1106635575392907/8879598841"
    const val TEST_NATIVE_ID = "ca-app-pub-1106635575392907/4940353835"

    private var interstitialAd: InterstitialAd? = null
    private var rewardedAd: RewardedAd? = null
    private var lastInterstitialShownMs = 0L

    fun nonPersonalizedRequest(): AdRequest {
        val extras = Bundle().apply { putString("npa", "1") }
        return AdRequest.Builder().addNetworkExtrasBundle(AdMobAdapter::class.java, extras).build()
    }

    fun preloadInterstitial(context: Context) {
        runCatching { InterstitialAd.load(context, TEST_INTERSTITIAL_ID, nonPersonalizedRequest(), object : InterstitialAdLoadCallback() {
            override fun onAdLoaded(ad: InterstitialAd) { interstitialAd = ad }
            override fun onAdFailedToLoad(err: LoadAdError) { interstitialAd = null }
        }) }
    }

    // Policy-safe: only call after an explicit user action inside an Activity (cooldown >= 90s)
    fun showInterstitialIfReady(activity: Activity) {
        val now = System.currentTimeMillis()
        if (now - lastInterstitialShownMs < 90_000L) return
        interstitialAd?.let { ad ->
            lastInterstitialShownMs = now
            ad.show(activity)
            interstitialAd = null
            preloadInterstitial(activity.applicationContext)
        }
    }

    fun preloadRewarded(context: Context) {
        runCatching { RewardedAd.load(context, TEST_REWARDED_ID, nonPersonalizedRequest(), object : RewardedAdLoadCallback() {
            override fun onAdLoaded(ad: RewardedAd) { rewardedAd = ad }
            override fun onAdFailedToLoad(err: LoadAdError) { rewardedAd = null }
        }) }
    }

    fun showRewardedForDeepSync(activity: Activity, onRewardEarned: () -> Unit) {
        rewardedAd?.let { ad ->
            ad.show(activity) { onRewardEarned() }
            rewardedAd = null
            preloadRewarded(activity.applicationContext)
        } ?: onRewardEarned()
    }
}

@Composable
fun TestBannerAd(modifier: Modifier = Modifier) {
    AndroidView(
        modifier = modifier.fillMaxWidth(),
        factory = { context ->
            AdView(context).apply {
                setAdSize(AdSize.BANNER)
                adUnitId = PolicySafeAdsManager.TEST_BANNER_ID
                loadAd(PolicySafeAdsManager.nonPersonalizedRequest())
            }
        }
    )
}
