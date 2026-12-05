package com.cctv.tv.player

import android.content.Context
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout

object PlatformPlayerFactory {

    fun create(
        context: Context,
        playerHostContainer: FrameLayout,
        fullscreenContainer: FrameLayout,
        initialPreferredQualityFn: String,
        initialPreferredQualityLabel: String,
        callbacks: PlayerCallbacks,
    ): LivePlayerController {
        val webView = WebView(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        playerHostContainer.removeAllViews()
        playerHostContainer.addView(webView)
        return WebViewLivePlayerController(
            webView = webView,
            fullscreenContainer = fullscreenContainer,
            initialPreferredQualityFn = initialPreferredQualityFn,
            initialPreferredQualityLabel = initialPreferredQualityLabel,
            callbacks = callbacks,
        )
    }
}
