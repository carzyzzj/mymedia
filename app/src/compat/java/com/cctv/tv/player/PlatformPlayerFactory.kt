package com.cctv.tv.player

import android.content.Context
import android.view.ViewGroup
import android.widget.FrameLayout
import org.mozilla.geckoview.GeckoView

object PlatformPlayerFactory {

    fun create(
        context: Context,
        playerHostContainer: FrameLayout,
        fullscreenContainer: FrameLayout,
        initialPreferredQualityFn: String,
        initialPreferredQualityLabel: String,
        callbacks: PlayerCallbacks,
    ): LivePlayerController {
        val geckoView = GeckoView(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        playerHostContainer.removeAllViews()
        playerHostContainer.addView(geckoView)
        return GeckoLivePlayerController(
            context = context.applicationContext,
            geckoView = geckoView,
            initialPreferredQualityFn = initialPreferredQualityFn,
            initialPreferredQualityLabel = initialPreferredQualityLabel,
            callbacks = callbacks,
        )
    }
}
