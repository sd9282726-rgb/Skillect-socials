package com.example

import android.content.Context
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.util.TypedValue
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.google.android.libraries.ads.mobile.sdk.common.LoadAdError
import com.google.android.libraries.ads.mobile.sdk.nativead.MediaView
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAd
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdLoader
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdLoaderCallback
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdRequest
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdView
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

private const val TEST_NATIVE_AD_UNIT_ID = "ca-app-pub-3940256099942544/2247696110"

@Composable
fun SkillectNativeAd(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    if (LocalInspectionMode.current) return
    val adsAllowed by SkillectAds.canRequestAds.collectAsState()
    val sdkReady by SkillectAds.adsSdkReady.collectAsState()
    val adUnitId = if (BuildConfig.ADMOB_TEST_MODE.toString().equals("true", ignoreCase = true)) TEST_NATIVE_AD_UNIT_ID else BuildConfig.ADMOB_NATIVE_AD_UNIT_ID
    var loadedAd by remember(adUnitId, adsAllowed, sdkReady) { mutableStateOf<NativeAd?>(null) }
    val adReference = remember(adUnitId, adsAllowed, sdkReady) { AtomicReference<NativeAd?>(null) }
    var failed by remember(adUnitId, adsAllowed, sdkReady) { mutableStateOf(false) }

    DisposableEffect(adUnitId, adsAllowed, sdkReady) {
        val disposed = AtomicBoolean(false)
        if (adsAllowed && sdkReady) {
            val request = NativeAdRequest.Builder(
                adUnitId,
                listOf(NativeAd.NativeAdType.NATIVE),
            ).build()
            NativeAdLoader.load(
                request,
                object : NativeAdLoaderCallback {
                    override fun onNativeAdLoaded(nativeAd: NativeAd) {
                        if (disposed.get()) {
                            nativeAd.destroy()
                        } else {
                            adReference.set(nativeAd)
                            loadedAd = nativeAd
                        }
                    }

                    override fun onAdFailedToLoad(adError: LoadAdError) {
                        if (!disposed.get()) failed = true
                    }
                },
            )
        }
        onDispose {
            disposed.set(true)
            adReference.getAndSet(null)?.destroy()
            loadedAd = null
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        if (loadedAd != null) {
            AndroidView(
                modifier = Modifier.fillMaxWidth(),
                factory = { createNativeAdView(context, loadedAd!!) },
                update = {},
            )
        } else {
            Text(
                text = if (failed) "Sponsored content unavailable" else "Sponsored",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.padding(12.dp),
            )
        }
    }
}

private fun createNativeAdView(context: Context, ad: NativeAd): NativeAdView {
    fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).toInt()
    val nativeRoot = NativeAdView(context).apply {
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
        setBackgroundColor(Color.WHITE)
        clipToOutline = true
    }
    val content = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(12), dp(14), dp(14))
    }
    val attribution = TextView(context).apply {
        text = "Ad"
        setTextColor(Color.DKGRAY)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        setPadding(dp(5), dp(2), dp(5), dp(2))
    }
    content.addView(attribution)

    val header = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = android.view.Gravity.CENTER_VERTICAL
    }
    val icon = ImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply {
            marginEnd = dp(10)
        }
    }
    val headline = TextView(context).apply {
        setTextColor(Color.BLACK)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    }
    header.addView(icon)
    header.addView(headline)
    content.addView(header)

    val body = TextView(context).apply {
        setTextColor(Color.DKGRAY)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setPadding(0, dp(8), 0, dp(8))
    }
    content.addView(body)

    val media = MediaView(context).apply {
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(180),
        ).apply { topMargin = dp(6) }
    }
    content.addView(media)

    val cta = Button(context).apply {
        isAllCaps = false
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(8) }
    }
    content.addView(cta)
    nativeRoot.addView(
        content,
        FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ),
    )

    nativeRoot.headlineView = headline
    nativeRoot.bodyView = body
    nativeRoot.iconView = icon
    nativeRoot.callToActionView = cta

    headline.text = ad.headline.orEmpty()
    body.text = ad.body.orEmpty()
    icon.setImageDrawable(ad.icon?.drawable)
    cta.text = ad.callToAction.orEmpty()
    body.visibility = if (ad.body.isNullOrBlank()) View.GONE else View.VISIBLE
    icon.visibility = if (ad.icon == null) View.GONE else View.VISIBLE
    cta.visibility = if (ad.callToAction.isNullOrBlank()) View.GONE else View.VISIBLE
    media.visibility = if (ad.mediaContent == null) View.GONE else View.VISIBLE
    ad.mediaContent?.let { media.mediaContent = it }

    nativeRoot.registerNativeAd(ad, media)
    return nativeRoot
}
