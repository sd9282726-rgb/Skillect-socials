package com.example

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.util.Log
import android.view.ViewGroup
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.google.android.libraries.ads.mobile.sdk.banner.AdView
import com.google.android.libraries.ads.mobile.sdk.banner.AdSize
import com.google.android.libraries.ads.mobile.sdk.banner.BannerAd
import com.google.android.libraries.ads.mobile.sdk.banner.BannerAdRequest
import com.google.android.libraries.ads.mobile.sdk.common.AdLoadCallback
import com.google.android.libraries.ads.mobile.sdk.common.LoadAdError

private const val TEST_BANNER_AD_UNIT_ID = "ca-app-pub-3940256099942544/9214589741"

@Composable
fun SkillectBannerAd(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() } ?: return
    if (LocalInspectionMode.current) return

    val screenWidth = LocalConfiguration.current.screenWidthDp
    val adWidth = (screenWidth - 32).coerceAtLeast(320)
    val adUnitId = if (com.example.BuildConfig.ADMOB_TEST_MODE) TEST_BANNER_AD_UNIT_ID
        else com.example.BuildConfig.ADMOB_FEED_BANNER_UNIT_ID
    val adSize = remember(adWidth) { AdSize.getLargeAnchoredAdaptiveBannerAdSize(activity, adWidth) }
    val adView = remember(activity, adUnitId) { AdView(activity) }
    val privacyOptionsRequired by SkillectAds.privacyOptionsRequired.collectAsState()

    DisposableEffect(adView) {
        onDispose {
            (adView.parent as? ViewGroup)?.removeView(adView)
            adView.destroy()
        }
    }

    LaunchedEffect(adView, adSize, adUnitId) {
        adView.loadAd(
            BannerAdRequest.Builder(adUnitId, adSize).build(),
            object : AdLoadCallback<BannerAd> {
                override fun onAdLoaded(ad: BannerAd) {
                    Log.d("SkillectAds", "Feed banner loaded.")
                }

                override fun onAdFailedToLoad(adError: LoadAdError) {
                    Log.w("SkillectAds", "Feed banner failed to load: $adError")
                }
            },
        )
    }

    Column(modifier = modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        AndroidView(factory = { adView }, modifier = Modifier.fillMaxWidth().wrapContentHeight())
        if (privacyOptionsRequired) {
            TextButton(onClick = { SkillectAds.showPrivacyOptions(activity) }) {
                Text("Ad privacy options")
            }
        }
    }
}

private fun Context.findActivity(): Activity? {
    var current: Context = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return current as? Activity
}
