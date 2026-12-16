package com.cctv.tv.data

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

object BridgeProfileStore {

    private const val TAG = "BridgeProfile"

    private const val ASSET_NAME = "profile.json"

    private const val CACHE_NAME = "bridge_profile.json"

    private const val REMOTE_URL = ""

    private const val EXPECTED_SHA256 = ""

    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 10_000

    @Volatile
    private var current: BridgeProfile = BridgeProfile.DEFAULT

    fun current(): BridgeProfile = current

    fun isRemoteEnabled(): Boolean = REMOTE_URL.isNotBlank()

    fun currentJsLiteral(): String = current.toJsLiteral()

    fun init(context: Context) {
        val app = context.applicationContext

        val cache = File(app.filesDir, CACHE_NAME)
        if (cache.exists()) {
            val parsed = runCatching {
                BridgeProfile.parse(cache.readText(), BridgeProfile.SOURCE_CACHE)
            }.getOrNull()
            if (parsed != null) {
                current = parsed
                Log.i(TAG, "loaded cache profile v${parsed.schemaVersion} at ${parsed.generatedAt}")
                return
            }

            runCatching { cache.delete() }
        }

        val asset = runCatching {
            BridgeProfile.parse(
                app.assets.open(ASSET_NAME).bufferedReader().use { it.readText() },
                BridgeProfile.SOURCE_ASSET,
            )
        }.getOrNull()
        if (asset != null) {
            current = asset
            Log.i(TAG, "loaded asset profile v${asset.schemaVersion} at ${asset.generatedAt}")
            return
        }

        current = BridgeProfile.DEFAULT
        Log.w(TAG, "no usable profile, falling back to built-in defaults")
    }

    fun refreshFromRemote(context: Context): Boolean {
        if (REMOTE_URL.isBlank()) return false
        val app = context.applicationContext

        val body = runCatching { httpGet(REMOTE_URL) }.getOrNull() ?: run {
            Log.w(TAG, "remote fetch failed")
            return false
        }

        if (EXPECTED_SHA256.isNotBlank()) {
            val actual = sha256(body)
            if (!actual.equals(EXPECTED_SHA256, ignoreCase = true)) {
                Log.w(TAG, "remote profile sha256 mismatch, ignored")
                return false
            }
        }

        val parsed = BridgeProfile.parse(body, BridgeProfile.SOURCE_REMOTE) ?: run {
            Log.w(TAG, "remote profile not parseable, ignored")
            return false
        }

        runCatching {
            File(app.filesDir, CACHE_NAME).writeText(body)
        }.onFailure { Log.w(TAG, "cache write failed: ${it.message}") }

        current = parsed
        Log.i(TAG, "remote profile applied v${parsed.schemaVersion} at ${parsed.generatedAt}")
        return true
    }

    fun reset(context: Context) {
        runCatching { File(context.applicationContext.filesDir, CACHE_NAME).delete() }
        current = BridgeProfile.DEFAULT
        init(context)
    }

    private fun httpGet(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("Accept", "application/json")
        }
        try {
            if (conn.responseCode !in 200..299) {
                throw IllegalStateException("http ${conn.responseCode}")
            }
            val text = conn.inputStream.bufferedReader().use { it.readText() }

            JSONObject(text).optInt("schemaVersion", 0)
            return text
        } finally {
            conn.disconnect()
        }
    }

    private fun sha256(text: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
