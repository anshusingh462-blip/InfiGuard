package com.infiguard.app.ads

import android.app.Activity
import android.content.Context
import android.graphics.Color as AndroidColor
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button as AndroidButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.google.ads.mediation.admob.AdMobAdapter
import com.google.android.gms.ads.*
import com.google.android.gms.ads.interstitial.InterstitialAd
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback
import com.google.android.gms.ads.nativead.NativeAdView
import com.google.android.gms.ads.rewarded.RewardedAd
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback

object PolicySafeAdsManager {
    const val TEST_BANNER_ID = "ca-app-pub-1106635575392907/5455359154"
    const val TEST_INTERSTITIAL_ID = "ca-app-pub-1106635575392907/4425348510"
    const val TEST_REWARDED_ID = "ca-app-pub-1106635575392907/8879598841"
    const val TEST_NATIVE_ID = "ca-app-pub-1106635575392907/4940353835"

    private var interstitialAd: InterstitialAd? = null
    private var rewardedAd: RewardedAd? = null
    private var lastInterstitialShownMs = 0L
    private const val PREF_BOOST_UNTIL_MS = "ad_free_boost_until_ms"
    private const val PREF_BOOST_LAST_ACTIVATED_MS = "ad_free_boost_last_activated_ms"

    fun isBoostActive(context: Context): Boolean {
        val until = context.applicationContext
            .getSharedPreferences("infiguard_prefs", Context.MODE_PRIVATE)
            .getLong(PREF_BOOST_UNTIL_MS, 0L)
        return System.currentTimeMillis() < until
    }

    fun getBoostRemainingText(context: Context): String? {
        val until = context.applicationContext
            .getSharedPreferences("infiguard_prefs", Context.MODE_PRIVATE)
            .getLong(PREF_BOOST_UNTIL_MS, 0L)
        val remMs = until - System.currentTimeMillis()
        if (remMs <= 0L) return null
        val hours = remMs / 3_600_000L
        val mins = (remMs % 3_600_000L) / 60_000L
        return "${hours}h ${mins}m left"
    }

    fun isBoostAvailable(context: Context): Boolean {
        if (isBoostActive(context)) return true
        val lastMs = context.applicationContext
            .getSharedPreferences("infiguard_prefs", Context.MODE_PRIVATE)
            .getLong(PREF_BOOST_LAST_ACTIVATED_MS, 0L)
        if (lastMs <= 0L) return true
        return (System.currentTimeMillis() - lastMs) >= 30L * 86_400_000L
    }

    fun activate24HourBoost(context: Context) {
        val now = System.currentTimeMillis()
        val until = now + 24L * 3_600_000L
        context.applicationContext
            .getSharedPreferences("infiguard_prefs", Context.MODE_PRIVATE)
            .edit()
            .putLong(PREF_BOOST_UNTIL_MS, until)
            .putLong(PREF_BOOST_LAST_ACTIVATED_MS, now)
            .commit()
    }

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
        if (isBoostActive(activity)) return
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

    fun showRewardedForDeepSync(
        activity: Activity,
        onRewardEarned: () -> Unit,
        onAdDismissedWithoutReward: () -> Unit = {}
    ) {
        val ad = rewardedAd
        if (ad == null) {
            preloadRewarded(activity.applicationContext)
            onRewardEarned()
            return
        }
        var earned = false
        ad.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdDismissedFullScreenContent() {
                rewardedAd = null
                preloadRewarded(activity.applicationContext)
                if (!earned) onAdDismissedWithoutReward()
            }

            override fun onAdFailedToShowFullScreenContent(adError: AdError) {
                rewardedAd = null
                preloadRewarded(activity.applicationContext)
                onRewardEarned()
            }
        }
        ad.show(activity) {
            earned = true
            onRewardEarned()
        }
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

@Composable
fun PopupNativeAd(modifier: Modifier = Modifier) {
    AndroidView(
        modifier = modifier.fillMaxWidth().padding(top = 6.dp, bottom = 4.dp),
        factory = { context ->
            val container = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }

            val fallbackBanner = AdView(context).apply {
                setAdSize(AdSize.BANNER)
                adUnitId = PolicySafeAdsManager.TEST_BANNER_ID
                loadAd(PolicySafeAdsManager.nonPersonalizedRequest())
            }
            container.addView(fallbackBanner)

            runCatching {
                val adLoader = AdLoader.Builder(context, PolicySafeAdsManager.TEST_NATIVE_ID)
                    .forNativeAd { nativeAd ->
                        val adView = NativeAdView(context)
                        val card = LinearLayout(context).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(24, 20, 24, 20)
                            setBackgroundColor(AndroidColor.parseColor("#1B2842"))
                        }
                        val badge = TextView(context).apply {
                            text = "Ad • Sponsored"
                            textSize = 10f
                            setTextColor(AndroidColor.parseColor("#38BDF8"))
                        }
                        val headline = TextView(context).apply {
                            text = nativeAd.headline ?: "Sponsored"
                            textSize = 14f
                            setTextColor(AndroidColor.parseColor("#F1F5F9"))
                        }
                        val body = TextView(context).apply {
                            text = nativeAd.body ?: ""
                            textSize = 12f
                            setTextColor(AndroidColor.parseColor("#94A3B8"))
                        }
                        val cta = AndroidButton(context).apply {
                            text = nativeAd.callToAction ?: "Learn More"
                            textSize = 12f
                            gravity = Gravity.CENTER
                        }
                        card.addView(badge)
                        card.addView(headline)
                        if (!nativeAd.body.isNullOrBlank()) card.addView(body)
                        card.addView(cta)

                        adView.headlineView = headline
                        adView.bodyView = body
                        adView.callToActionView = cta
                        adView.addView(card)
                        adView.setNativeAd(nativeAd)

                        fallbackBanner.destroy()
                        container.removeAllViews()
                        container.addView(adView)
                    }
                    .build()
                adLoader.loadAd(PolicySafeAdsManager.nonPersonalizedRequest())
            }
            container
        }
    )
}
