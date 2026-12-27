package de.autoknigge.pdfreader

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import android.widget.Toast
import com.google.android.gms.ads.AdListener
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.appopen.AppOpenAd
import com.google.android.ump.ConsentInformation
import com.google.android.ump.ConsentRequestParameters
import com.google.android.gms.ads.AdLoader
import com.google.android.gms.ads.nativead.MediaView
import com.google.android.gms.ads.nativead.NativeAd
import com.google.android.gms.ads.nativead.NativeAdView
import com.google.android.ump.UserMessagingPlatform

/**
 * Einwilligungsabfrage (Google UMP) und Banner am Fuß der App.
 * Der Banner-Platz ist fest reserviert, das Layout springt also nicht.
 */
class AdManager(
    private val activity: Activity,
    private val container: FrameLayout,
    private val adSettingsLink: View?,
    private val withStartAd: Boolean = false
) {
    private var started = false
    private var adsInitialized = false
    private var adView: AdView? = null
    private var retries = 0
    private val retryHandler = Handler(Looper.getMainLooper())

    fun start() {
        if (started) return
        started = true

        val info = UserMessagingPlatform.getConsentInformation(activity)

        // Hat der Nutzer früher schon entschieden, kann es sofort losgehen.
        if (info.canRequestAds()) initAds()

        info.requestConsentInfoUpdate(
            activity,
            ConsentRequestParameters.Builder().build(),
            {
                UserMessagingPlatform.loadAndShowConsentFormIfRequired(activity) {
                    updateAdSettingsLink(info)
                    if (info.canRequestAds()) initAds()
                }
            },
            {
                if (info.canRequestAds()) initAds()
            }
        )
        updateAdSettingsLink(info)
    }

    private fun updateAdSettingsLink(info: ConsentInformation) {
        val required = info.privacyOptionsRequirementStatus ==
            ConsentInformation.PrivacyOptionsRequirementStatus.REQUIRED
        adSettingsLink?.setOnClickListener {
            if (required) {
                UserMessagingPlatform.showPrivacyOptionsForm(activity) {
                    if (info.canRequestAds()) initAds()
                }
            } else {
                Toast.makeText(activity, "Für deine Region sind keine weiteren Werbe-Einstellungen nötig.", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun initAds() {
        if (adsInitialized) return
        adsInitialized = true
        MobileAds.initialize(activity) { }
        loadBanner()
        if (withStartAd) loadStartAd()
    }

    /** Kurze Anzeige beim Start: nur einmal je App-Start, nur wenn sie schnell genug geladen ist. */
    private fun loadStartAd() {
        if (startAdHandled) return
        startAdHandled = true
        var timedOut = false
        val handler = Handler(Looper.getMainLooper())
        handler.postDelayed({ timedOut = true }, 4000)
        AppOpenAd.load(
            activity,
            BuildConfig.ADMOB_OPEN_ID,
            AdRequest.Builder().build(),
            object : AppOpenAd.AppOpenAdLoadCallback() {
                override fun onAdLoaded(ad: AppOpenAd) {
                    handler.removeCallbacksAndMessages(null)
                    if (timedOut || activity.isFinishing || activity.isDestroyed) return
                    ad.fullScreenContentCallback = object : FullScreenContentCallback() {}
                    ad.show(activity)
                }

                override fun onAdFailedToLoad(error: LoadAdError) {
                    handler.removeCallbacksAndMessages(null)
                }
            }
        )
    }

    private fun loadBanner() {
        val dm = activity.resources.displayMetrics
        val widthPx = if (container.width > 0) container.width else dm.widthPixels
        val widthDp = (widthPx / dm.density).toInt()

        val view = AdView(activity)
        view.adUnitId = BuildConfig.ADMOB_BANNER_ID
        view.setAdSize(AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(activity, widthDp))
        container.removeAllViews()
        container.addView(view)
        adView = view
        view.adListener = object : AdListener() {
            override fun onAdLoaded() {
                retries = 0
            }

            override fun onAdFailedToLoad(error: LoadAdError) {
                // Kein Fill: nach einer Pause erneut versuchen (30, 60 und 120 Sekunden).
                if (adView !== view || retries >= 3) return
                val wait = 30_000L shl retries
                retries++
                retryHandler.postDelayed({
                    if (adView === view) view.loadAd(AdRequest.Builder().build())
                }, wait)
            }
        }
        view.loadAd(AdRequest.Builder().build())
    }

    fun pause() {
        adView?.pause()
    }

    fun resume() {
        adView?.resume()
    }

    fun destroy() {
        nativeAd?.destroy(); nativeAd = null
        retryHandler.removeCallbacksAndMessages(null)
        adView?.destroy()
        adView = null
    }

    private var nativeAd: NativeAd? = null

    /** Native Anzeige im Testergebnis. Bleibt unsichtbar, wenn Werbung nicht erlaubt oder nicht verfügbar ist. */
    fun loadNative(container: android.widget.LinearLayout, gold: Int, ink: Int, panel: Int) {
        container.visibility = View.GONE
        if (activity.isFinishing || activity.isDestroyed) return
        if (!UserMessagingPlatform.getConsentInformation(activity).canRequestAds()) return
        AdLoader.Builder(activity, BuildConfig.ADMOB_NATIVE_ID)
            .forNativeAd { ad ->
                if (activity.isDestroyed || activity.isFinishing) { ad.destroy(); return@forNativeAd }
                nativeAd?.destroy()
                nativeAd = ad
                container.removeAllViews()
                container.addView(buildNative(ad, gold, ink, panel), android.widget.LinearLayout.LayoutParams(-1, -2))
                container.visibility = View.VISIBLE
            }
            .withAdListener(object : AdListener() {
                override fun onAdFailedToLoad(error: LoadAdError) { container.visibility = View.GONE }
            })
            .build().loadAd(AdRequest.Builder().build())
    }

    private fun buildNative(ad: NativeAd, gold: Int, ink: Int, panel: Int): NativeAdView {
        val d = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val view = NativeAdView(activity)
        val col = android.widget.LinearLayout(activity).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(12))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(panel); cornerRadius = dp(14).toFloat(); setStroke(dp(1), gold)
            }
        }
        col.addView(android.widget.TextView(activity).apply {
            text = "Anzeige"; textSize = 11f; setTextColor(0xFF1A1200.toInt()); setBackgroundColor(gold)
            setPadding(dp(6), dp(1), dp(6), dp(1))
        }, android.widget.LinearLayout.LayoutParams(-2, -2))
        val head = android.widget.TextView(activity).apply {
            text = ad.headline; textSize = 16f; setTextColor(gold); typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        col.addView(head, android.widget.LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        view.headlineView = head
        val media = MediaView(activity)
        col.addView(media, android.widget.LinearLayout.LayoutParams(-1, dp(150)).apply { topMargin = dp(6) })
        view.mediaView = media
        ad.body?.let {
            val body = android.widget.TextView(activity).apply { text = it; textSize = 13f; setTextColor(ink) }
            col.addView(body, android.widget.LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
            view.bodyView = body
        }
        ad.callToAction?.let {
            val cta = android.widget.Button(activity).apply { text = it; isAllCaps = false; isClickable = false }
            col.addView(cta, android.widget.LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            view.callToActionView = cta
        }
        view.addView(col)
        view.setNativeAd(ad)
        return view
    }

    companion object {
        private var startAdHandled = false
    }
}
