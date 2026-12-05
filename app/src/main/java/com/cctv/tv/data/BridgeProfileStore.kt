package com.cctv.tv.data

import android.content.Context
import android.util.Log
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

object BridgeProfileStore {

    private const val TAG = "BridgeProfile"
    private const val ASSET_NAME = "profile.json"
    private const val CACHE_NAME = "bridge_profile.json"
    private const val REMOTE_URL =
        "https://gist.githubusercontent.com/carzyzzj/913ccdde3a4de09c7743e08fc9b6c265/raw/profile.json"

    /**
     * 依次尝试的下载地址：先直连，再用公共加速前缀（国内网络直连 gist 经常拿不到），
     * 任何一个返回且能通过 schema 校验就采用。
     */
    private val REMOTE_ENDPOINTS: List<String> = listOf(
        REMOTE_URL,
        "https://gh-proxy.org/" + REMOTE_URL,
        "https://v4.gh-proxy.org/" + REMOTE_URL
    )
    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 10_000

    enum class RefreshResult { UPDATED, UNCHANGED, DISABLED, FAILED }

    @Volatile
    private var current: BridgeProfile = BridgeProfile.DEFAULT

    @Volatile
    private var lastError: String = ""

    fun current(): BridgeProfile = current

    fun currentJsLiteral(): String = current.toJsLiteral()

    fun error(): String = lastError

    fun isRemoteEnabled(): Boolean = REMOTE_URL.isNotBlank()

    fun init(context: Context) {
        val cached = readCache(context)
        if (cached != null) {
            current = cached
            return
        }
        val fromAsset = readAsset(context)
        if (fromAsset != null) {
            current = fromAsset
        }
    }

    fun refreshFromRemote(context: Context): RefreshResult {
        if (!isRemoteEnabled()) return RefreshResult.DISABLED
        var lastFailure: Exception? = null
        for (endpoint in REMOTE_ENDPOINTS) {
            val url = endpoint + (if (endpoint.contains('?')) "&" else "?") + "t=" + System.currentTimeMillis()
            try {
                val body = httpGet(url)
                val parsed = BridgeProfile.parse(body, BridgeProfile.SOURCE_REMOTE)
                if (parsed == null) {
                    lastError = "schema invalid"
                    Log.w(TAG, "remote profile rejected: " + hostOf(endpoint))
                    continue
                }
                if (parsed.toJsLiteral() == current.toJsLiteral()) {
                    lastError = ""
                    return RefreshResult.UNCHANGED
                }
                writeCache(context, body)
                current = parsed
                lastError = ""
                Log.i(TAG, "profile updated via " + hostOf(endpoint))
                return RefreshResult.UPDATED
            } catch (e: Exception) {
                lastFailure = e
                Log.w(TAG, "endpoint failed (" + hostOf(endpoint) + "): " + e.message.orEmpty())
            }
        }
        lastError = lastFailure?.message.orEmpty()
        Log.w(TAG, "refresh failed: " + lastError)
        return RefreshResult.FAILED
    }

    private fun hostOf(endpoint: String): String = try {
        URL(endpoint).host
    } catch (e: Exception) {
        endpoint
    }

    fun reset(context: Context) {
        val file = File(context.filesDir, CACHE_NAME)
        if (file.exists()) file.delete()
        current = readAsset(context) ?: BridgeProfile.DEFAULT
    }

    private fun readAsset(context: Context): BridgeProfile? {
        return try {
            val text = context.assets.open(ASSET_NAME).bufferedReader().use { it.readText() }
            BridgeProfile.parse(text, BridgeProfile.SOURCE_ASSET)
        } catch (e: Exception) {
            null
        }
    }

    private fun readCache(context: Context): BridgeProfile? {
        return try {
            val file = File(context.filesDir, CACHE_NAME)
            if (!file.exists()) return null
            BridgeProfile.parse(file.readText(), BridgeProfile.SOURCE_REMOTE)
        } catch (e: Exception) {
            null
        }
    }

    private fun writeCache(context: Context, body: String) {
        try {
            File(context.filesDir, CACHE_NAME).writeText(body)
        } catch (e: Exception) {
            Log.w(TAG, "cache write failed")
        }
    }

    private fun httpGet(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = CONNECT_TIMEOUT_MS
        conn.readTimeout = READ_TIMEOUT_MS
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("Accept", "application/json")
        conn.setRequestProperty("Cache-Control", "no-cache")
        try {
            if (conn.responseCode != HttpURLConnection.HTTP_OK) {
                throw IllegalStateException("http " + conn.responseCode)
            }
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
}
