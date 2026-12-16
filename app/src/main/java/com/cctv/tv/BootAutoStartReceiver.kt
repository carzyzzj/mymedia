package com.cctv.tv

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.cctv.tv.data.AppPreferences

/**
 * 开机自启：先拉起守护服务，再把主界面顶到前台。
 * 升级安装（MY_PACKAGE_REPLACED）也会重新拉起，避免更新后要手动点一次。
 */
class BootAutoStartReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action !in BOOT_ACTIONS) return

        val wantsAutoStart = AppPreferences.isAutoStartEnabled(context)
        val wantsKeepAlive = AppPreferences.isKeepAliveEnabled(context)
        if (!wantsAutoStart && !wantsKeepAlive) return

        Log.i(TAG, "boot action received: $action (autoStart=$wantsAutoStart keepAlive=$wantsKeepAlive)")

        if (wantsKeepAlive) {
            KeepAliveService.startKeepAlive(context)
        }
        if (!wantsAutoStart) return

        val pending = goAsync()
        Handler(Looper.getMainLooper()).postDelayed(
            {
                try {
                    val launch = Intent(context, MainActivity::class.java).apply {
                        addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK or
                                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                Intent.FLAG_ACTIVITY_SINGLE_TOP,
                        )
                        putExtra(MainActivity.EXTRA_LAUNCHED_FROM_BOOT, true)
                    }
                    context.startActivity(launch)
                } catch (t: Throwable) {
                    Log.w(TAG, "auto start after boot failed", t)
                } finally {
                    pending.finish()
                }
            },
            BOOT_START_DELAY_MS,
        )
    }

    companion object {
        private const val TAG = "BootAutoStart"
        private const val BOOT_START_DELAY_MS = 2500L

        private val BOOT_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            "android.intent.action.QUICKBOOT_POWERON",
            "com.htc.intent.action.QUICKBOOT_POWERON",
            Intent.ACTION_MY_PACKAGE_REPLACED,
        )
    }
}