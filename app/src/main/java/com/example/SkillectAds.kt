package com.example

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import com.google.android.libraries.ads.mobile.sdk.MobileAds
import com.google.android.libraries.ads.mobile.sdk.initialization.InitializationConfig
import com.google.android.libraries.ads.mobile.sdk.common.RequestConfiguration
import com.google.android.ump.ConsentInformation
import com.google.android.ump.ConsentRequestParameters
import com.google.android.ump.UserMessagingPlatform
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean

object SkillectAds {
    private val _canRequestAds = MutableStateFlow(false)
    val canRequestAds: StateFlow<Boolean> = _canRequestAds.asStateFlow()

    private val _adsSdkReady = MutableStateFlow(false)
    val adsSdkReady: StateFlow<Boolean> = _adsSdkReady.asStateFlow()

    private val _privacyOptionsRequired = MutableStateFlow(false)
    val privacyOptionsRequired: StateFlow<Boolean> = _privacyOptionsRequired.asStateFlow()

    private val consentRequestInProgress = AtomicBoolean(false)
    private val initializationStarted = AtomicBoolean(false)
    @Volatile private var consentInformation: ConsentInformation? = null

    fun clearAdEligibility() {
        _canRequestAds.value = false
    }

    /** Refresh UMP consent only after the signed-in profile confirms the viewer is 18+. */
    fun requestConsent(context: Context) {
        val activity = context.findActivity() ?: return
        if (!consentRequestInProgress.compareAndSet(false, true)) return

        val info = UserMessagingPlatform.getConsentInformation(activity)
        consentInformation = info
        info.requestConsentInfoUpdate(
            activity,
            ConsentRequestParameters.Builder().build(),
            {
                UserMessagingPlatform.loadAndShowConsentFormIfRequired(activity) {
                    consentRequestInProgress.set(false)
                    updateConsentState(info, activity)
                }
            },
            {
                consentRequestInProgress.set(false)
                updateConsentState(info, activity)
            },
        )
    }

    fun showPrivacyOptions(context: Context) {
        val activity = context.findActivity() ?: return
        val info = consentInformation ?: UserMessagingPlatform.getConsentInformation(activity)
        UserMessagingPlatform.showPrivacyOptionsForm(activity) {
            updateConsentState(info, activity)
        }
    }

    private fun updateConsentState(info: ConsentInformation, context: Context) {
        val allowed = info.canRequestAds()
        _canRequestAds.value = allowed
        _privacyOptionsRequired.value =
            info.privacyOptionsRequirementStatus ==
                ConsentInformation.PrivacyOptionsRequirementStatus.REQUIRED
        if (allowed) initializeSdk(context)
    }

    private fun initializeSdk(context: Context) {
        if (_adsSdkReady.value || !initializationStarted.compareAndSet(false, true)) return
        Thread {
            try {
                val requestConfiguration = RequestConfiguration.Builder()
                    .setMaxAdContentRating(RequestConfiguration.MaxAdContentRating.MAX_AD_CONTENT_RATING_G)
                    .build()
                MobileAds.initialize(
                    context.applicationContext,
                    InitializationConfig.Builder(com.example.BuildConfig.ADMOB_APP_ID)
                        .setRequestConfiguration(requestConfiguration)
                        .build(),
                ) {
                    _adsSdkReady.value = true
                }
            } catch (_: Exception) {
                initializationStarted.set(false)
                _adsSdkReady.value = false
            }
        }.start()
    }

    private fun Context.findActivity(): Activity? {
        var current: Context = this
        while (current is ContextWrapper) {
            if (current is Activity) return current
            current = current.baseContext
        }
        return current as? Activity
    }
}
