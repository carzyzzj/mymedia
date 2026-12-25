package com.cctv.tv.data

import android.content.Context
import android.util.Log
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

object BridgeProfileStore {

    private const val TAG = "BridgeProfile"
    private const val ASSET_NAME = "profile.json"
    private const val CACHE_NAME = "bridge_profile.json"

    private const val GIST_RAW_BASE =
        "https://gist.githubusercontent.com/carzyzzj/913ccdde3a4de09c7743e08fc9b6c265/raw/"
    private const val REMOTE_URL = GIST_RAW_BASE + "profile.json"

    /** 每天由 endpoints.yml 实测排序后写回 gist 的候选表 */
    private const val RANKING_URL = GIST_RAW_BASE + "endpoints.json"

    /**
     * 内置候选前缀（""=直连）。第一次运行、或线上排序还没拉到时用这份顺序。
     * 顺序按 2026-12 实测：能取回 gist 原文且中位耗时靠前的排在前面。
     */
    private val BUILTIN_PREFIXES: List<String> = listOf(
        "",
        "https://fastgit.cc/",
        "https://xsadwsd.kdns.fr/",
        "https://api.gitproxy.dev/",
        "https://ghproxy.imciel.com/",
        "https://tvv.tw/",
        "https://gh-proxy.com/",
        "https://ghproxy.net/",
        "https://gh-proxy.org/",
        "https://v4.gh-proxy.org/"
    )

    /** 每次最多并发试几个：太多了会把公益代理打限流，太少了选不出最快的 */
    private const val MAX_CANDIDATES = 8
    private const val CONNECT_TIMEOUT_MS = 6_000
    private const val READ_TIMEOUT_MS = 8_000

    /** 并发竞速的整体预算：超时就当这轮失败，等下个周期再试 */
    private const val RACE_BUDGET_MS = 10_000L

    /** 远端 profile 的成功检查结果在 12 小时内复用，避免每次冷启动都重新拉一遍 */
    private const val REFRESH_TTL_MS = 12 * 60 * 60 * 1000L

    enum class RefreshResult { UPDATED, UNCHANGED, DISABLED, FAILED }

    private data class Hit(val prefix: String, val body: String)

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

    fun refreshFromRemote(context: Context, force: Boolean = false): RefreshResult {
        if (!isRemoteEnabled()) return RefreshResult.DISABLED
        val now = System.currentTimeMillis()
        if (!force) {
            // 12 小时内成功检查过就不再重复拉
            val last = AppPreferences.configUpdatedAt(context)
            val age = now - last
            if (last > 0L && age >= 0L && age < REFRESH_TTL_MS) {
                Log.i(TAG, "skip remote refresh, last check " + (age / 60_000L) + " min ago")
                return RefreshResult.UNCHANGED
            }
        }
        // 并发竞速：谁先拿回一份能通过 schema 校验的 profile 就用谁，天然选出当前最快的线路
        val hit = race(context) ?: run {
            lastError = "all endpoints failed"
            Log.w(TAG, "refresh failed: " + lastError)
            return RefreshResult.FAILED
        }
        val parsed = BridgeProfile.parse(hit.body, BridgeProfile.SOURCE_REMOTE) ?: run {
            lastError = "schema invalid"
            return RefreshResult.FAILED
        }
        AppPreferences.setConfigUpdatedAt(context, now)
        // 顺手用这条通路刷新一下“每天实测”的候选排序，下次竞速按新顺序起跑
        val appContext = context.applicationContext
        Thread {
            refreshRanking(appContext, hit.prefix)
        }.start()
        if (parsed.toJsLiteral() == current.toJsLiteral()) {
            lastError = ""
            return RefreshResult.UNCHANGED
        }
        writeCache(context, hit.body)
        current = parsed
        lastError = ""
        Log.i(TAG, "profile updated via " + hostOf(hit.prefix))
        return RefreshResult.UPDATED
    }

    /** 候选顺序：先用线上实测排序（存在本地），剩下的用内置顺序补齐 */
    private fun candidates(context: Context): List<String> {
        val stored = AppPreferences.endpointOrder(context)
            .split('\n')
            .map { it.trim() }
            .filter { it.isEmpty() || (it.startsWith("https://") && it.endsWith("/")) }
        val merged = ArrayList<String>(MAX_CANDIDATES)
        (stored + BUILTIN_PREFIXES).forEach { prefix ->
            if (merged.size < MAX_CANDIDATES && !merged.contains(prefix)) merged.add(prefix)
        }
        return merged
    }

    private fun race(context: Context): Hit? {
        val prefixes = candidates(context)
        if (prefixes.isEmpty()) return null
        val queue = LinkedBlockingQueue<Pair<String, String?>>()
        val pool = Executors.newFixedThreadPool(prefixes.size)
        prefixes.forEach { prefix ->
            pool.execute {
                var body: String? = null
                try {
                    val text = httpGet(withCacheBuster(prefix, REMOTE_URL))
                    if (BridgeProfile.parse(text, BridgeProfile.SOURCE_REMOTE) != null) {
                        body = text
                    } else {
                        Log.w(TAG, "endpoint returned non-profile body: " + hostOf(prefix))
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "endpoint failed (" + hostOf(prefix) + "): " + e.message.orEmpty())
                }
                queue.offer(prefix to body)
            }
        }
        var hit: Hit? = null
        var finished = 0
        val deadline = System.currentTimeMillis() + RACE_BUDGET_MS
        try {
            while (finished < prefixes.size) {
                val left = deadline - System.currentTimeMillis()
                if (left <= 0L) break
                val item = queue.poll(left, TimeUnit.MILLISECONDS) ?: break
                finished++
                val body = item.second
                if (body != null) {
                    hit = Hit(item.first, body)
                    break
                }
            }
        } finally {
            pool.shutdownNow()
        }
        return hit
    }

    /**
     * 用刚刚跑通的那条前缀把 endpoints.json 拉回来，保存排序。
     * 失败无所谓：下次还是按内置顺序竞速。
     */
    private fun refreshRanking(context: Context, viaPrefix: String) {
        try {
            val text = httpGet(withCacheBuster(viaPrefix, RANKING_URL))
            val array = org.json.JSONObject(text).optJSONArray("ranked") ?: return
            val list = ArrayList<String>()
            for (i in 0 until array.length()) {
                val prefix = array.optString(i, "")
                if (prefix.isEmpty() || (prefix.startsWith("https://") && prefix.endsWith("/"))) {
                    list.add(prefix)
                }
            }
            if (list.isNotEmpty()) {
                AppPreferences.setEndpointOrder(context, list.joinToString("\n"))
                Log.i(TAG, "endpoint ranking updated, best=" + hostOf(list[0]))
            }
        } catch (e: Exception) {
            Log.i(TAG, "endpoint ranking skipped: " + e.message.orEmpty())
        }
    }

    private fun withCacheBuster(prefix: String, url: String): String {
        val sep = if (url.contains('?')) "&" else "?"
        return prefix + url + sep + "t=" + System.currentTimeMillis()
    }

    private fun hostOf(prefix: String): String {
        if (prefix.isBlank()) return "direct"
        return try {
            URL(prefix).host
        } catch (e: Exception) {
            prefix
        }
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
