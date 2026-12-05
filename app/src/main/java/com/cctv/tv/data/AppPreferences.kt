package com.cctv.tv.data

import android.content.Context

object AppPreferences {

    const val FILE_NAME = "cctv_tv_prefs"

    const val KEY_PREFERRED_QUALITY_FN = "preferred_quality_fn"
    const val KEY_PREFERRED_QUALITY_LABEL = "preferred_quality_label"
    const val KEY_AUTO_START_ON_BOOT = "auto_start_on_boot"
    const val KEY_REFRESH_ON_WAKE = "refresh_on_wake"

    fun isAutoStartEnabled(context: Context): Boolean {
        return context.applicationContext
            .getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_START_ON_BOOT, false)
    }

    fun setAutoStartEnabled(context: Context, enabled: Boolean) {
        context.applicationContext
            .getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_AUTO_START_ON_BOOT, enabled)
            .apply()
    }

    fun isRefreshOnWakeEnabled(context: Context): Boolean {
        return context.applicationContext
            .getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_REFRESH_ON_WAKE, true)
    }

    fun setRefreshOnWakeEnabled(context: Context, enabled: Boolean) {
        context.applicationContext
            .getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_REFRESH_ON_WAKE, enabled)
            .apply()
    }
}
