package com.cctv.tv.data

import android.content.Context
import com.cctv.tv.BuildConfig

object AppPreferences {

    const val FILE_NAME = "cctv_tv_prefs"

    const val KEY_PREFERRED_QUALITY_FN = "preferred_quality_fn"
    const val KEY_PREFERRED_QUALITY_LABEL = "preferred_quality_label"
    const val KEY_AUTO_START_ON_BOOT = "auto_start_on_boot"
    const val KEY_REFRESH_ON_WAKE = "refresh_on_wake"
    const val KEY_CONFIG_AUTO_UPDATE = "config_auto_update"
    const val KEY_CONFIG_UPDATED_AT = "config_updated_at"
    const val KEY_KEEP_ALIVE = "keep_alive"
    const val KEY_START_PID = "start_pid"
    const val KEY_ENDPOINT_ORDER = "endpoint_order"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

    /** 老人专用版默认全开：开机就进直播、被切走自动回来 */
    fun isAutoStartEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_AUTO_START_ON_BOOT, BuildConfig.IS_ELDER)
    }

    fun setAutoStartEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_START_ON_BOOT, enabled).apply()
    }

    fun isKeepAliveEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_KEEP_ALIVE, BuildConfig.IS_ELDER)
    }

    fun setKeepAliveEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_KEEP_ALIVE, enabled).apply()
    }

    /**
     * 上次成功定位到的默认频道 pid。第二次开机起可以直接带上 pid 打开，
     * 省掉"先播别的频道再切换"那一下。
     */
    fun startPid(context: Context): String {
        return prefs(context).getString(KEY_START_PID, "").orEmpty()
    }

    fun setStartPid(context: Context, pid: String) {
        prefs(context).edit().putString(KEY_START_PID, pid).apply()
    }

    fun isRefreshOnWakeEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_REFRESH_ON_WAKE, true)
    }

    fun setRefreshOnWakeEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_REFRESH_ON_WAKE, enabled).apply()
    }

    fun isConfigAutoUpdateEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_CONFIG_AUTO_UPDATE, true)
    }

    fun setConfigAutoUpdateEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_CONFIG_AUTO_UPDATE, enabled).apply()
    }

    fun configUpdatedAt(context: Context): Long {
        return prefs(context).getLong(KEY_CONFIG_UPDATED_AT, 0L)
    }

    fun setConfigUpdatedAt(context: Context, at: Long) {
        prefs(context).edit().putLong(KEY_CONFIG_UPDATED_AT, at).apply()
    }

    /** 线上实测的加速前缀排序（每行一个，空行=直连），用来决定下次竞速的起跑顺序 */
    fun endpointOrder(context: Context): String {
        return prefs(context).getString(KEY_ENDPOINT_ORDER, "").orEmpty()
    }

    fun setEndpointOrder(context: Context, order: String) {
        prefs(context).edit().putString(KEY_ENDPOINT_ORDER, order).apply()
    }
}