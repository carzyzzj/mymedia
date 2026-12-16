package com.cctv.tv

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.cctv.tv.data.AppPreferences

/**
 * 常驻守护：
 * 1. 前台服务常驻，降低被系统回收的概率（START_STICKY，被杀后自动重建）；
 * 2. 每 2 秒检查一次自己是否在前台，连续 2 次不在前台就把主界面拉回来；
 * 3. 任务被划掉（onTaskRemoved）也会把自己拉回来；
 * 4. 只在屏幕点亮（交互态）和守护开关打开时动作，夜里熄屏不会自己唤醒电视。
 *
 * 目标设备是 Android 9 的盒子，后台启动 Activity 没有 Android 10+ 的限制；
 * 在更高版本上 startActivity 可能被拦，这里额外用全屏通知兜底（高版本才需要）。
 */
class KeepAliveService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private var missCount = 0
    private var lastFullScreenNotifyAt = 0L
    private var lastLaunchAtElapsed = 0L

    private val tickRunnable = object : Runnable {
        override fun run() {
            // 熄屏时守护本来就不会动作（checkForeground 里直接跳过），
            // 别继续每 1.5 秒唤醒一次主线程（一夜上万次），放宽到 10 秒。
            val screenOn = checkForeground()
            handler.postDelayed(this, if (screenOn) CHECK_INTERVAL_MS else SCREEN_OFF_INTERVAL_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        // 用户刚主动关掉守护，或开关已经关着：别闪前台通知，直接退掉
        if (userStopped || !AppPreferences.isKeepAliveEnabled(this)) {
            Log.i(TAG, "keep-alive disabled on create, stopping")
            stopSelf()
            return
        }
        createChannel()
        startForegroundCompat()
        isRunning = true
        AppForegroundState.lastUserExitAtElapsed = 0L
        handler.postDelayed(tickRunnable, CHECK_INTERVAL_MS)
        Log.i(TAG, "keep-alive service created")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!AppPreferences.isKeepAliveEnabled(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // 开关已经关掉（例如刚在菜单里关了守护）就别再把自己拉回来了
        if (userStopped || !AppPreferences.isKeepAliveEnabled(this)) {
            super.onTaskRemoved(rootIntent)
            return
        }
        // 任务被划掉：稍等再把自己拉回来（给系统一点收尾时间）
        Log.i(TAG, "task removed, relaunching")
        handler.postDelayed({ launchApp("task-removed") }, RELAUNCH_AFTER_REMOVE_MS)
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        isRunning = false
        Log.w(TAG, "keep-alive service destroyed")
        // 用户主动关闭时不再自启；只有系统杀掉时才尝试拉起
        if (!userStopped && AppPreferences.isKeepAliveEnabled(this)) {
            runCatching { startKeepAlive(this) }
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /** @return 屏幕是否亮着；灭屏时调用方应放慢轮询节奏 */
    private fun checkForeground(): Boolean {
        if (!AppPreferences.isKeepAliveEnabled(this)) {
            stopSelf()
            return true
        }
        if (!isScreenInteractive()) {
            missCount = 0
            return false
        }
        // 用户主动去系统设置里改东西，先别抢回来
        if (SystemClock.elapsedRealtime() < pausedUntilElapsed) {
            missCount = 0
            return true
        }
        if (AppForegroundState.isActivityResumed) {
            missCount = 0
            return true
        }

        // 刚被用户主动退出（按返回 / 划掉），先避让一会儿，别跟人抢
        val sinceExit = SystemClock.elapsedRealtime() - AppForegroundState.lastUserExitAtElapsed
        if (AppForegroundState.lastUserExitAtElapsed > 0L && sinceExit < USER_EXIT_GRACE_MS) return true

        missCount++
        Log.d(TAG, "not foreground, miss=$missCount")
        // 刚拉过一次就等它冷启动起来，别连着拉好几次把播放器打出毛病
        if (SystemClock.elapsedRealtime() - lastLaunchAtElapsed < LAUNCH_COOLDOWN_MS) return true
        if (missCount < MISS_THRESHOLD) return true
        missCount = 0
        launchApp("not-foreground")
        return true
    }

    private fun launchApp(reason: String) {
        lastLaunchAtElapsed = SystemClock.elapsedRealtime()
        val launch = Intent(this, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT,
            )
            putExtra(MainActivity.EXTRA_LAUNCHED_BY_GUARD, true)
        }
        try {
            startActivity(launch)
            Log.i(TAG, "relaunched app ($reason)")
        } catch (t: Throwable) {
            Log.w(TAG, "relaunch failed ($reason)", t)
        }
        // Android 10+ 后台启动 Activity 会被拦，用全屏通知兜底
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            notifyFullScreen(launch)
        }
    }

    private fun notifyFullScreen(launch: Intent) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastFullScreenNotifyAt < FULL_SCREEN_NOTIFY_INTERVAL_MS) return
        lastFullScreenNotifyAt = now
        val pi = PendingIntent.getActivity(
            this,
            0,
            launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_ID_FULLSCREEN)
            .setSmallIcon(R.drawable.ic_app_launcher)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.keep_alive_running_notice))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setContentIntent(pi)
            .setFullScreenIntent(pi, true)
            .setAutoCancel(true)
            .build()
        runCatching {
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .notify(NOTIFICATION_ID_FULLSCREEN, notification)
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val keepAlive = NotificationChannel(
            CHANNEL_ID_KEEP_ALIVE,
            getString(R.string.app_name),
            NotificationManager.IMPORTANCE_MIN,
        ).apply {
            description = getString(R.string.keep_alive_running_notice)
            setShowBadge(false)
        }
        manager.createNotificationChannel(keepAlive)
        val fullScreen = NotificationChannel(
            CHANNEL_ID_FULLSCREEN,
            getString(R.string.menu_keep_alive_title),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            setShowBadge(false)
        }
        manager.createNotificationChannel(fullScreen)
    }

    private fun startForegroundCompat() {
        val pi = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID_KEEP_ALIVE)
            .setSmallIcon(R.drawable.ic_app_launcher)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.keep_alive_running_notice))
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setOngoing(true)
            .setContentIntent(pi)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID_KEEP_ALIVE,
                notification,
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID_KEEP_ALIVE, notification)
        }
    }

    private fun isScreenInteractive(): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return pm.isInteractive
    }

    companion object {
        private const val TAG = "KeepAlive"
        private const val CHANNEL_ID_KEEP_ALIVE = "keep_alive"
        private const val CHANNEL_ID_FULLSCREEN = "keep_alive_fullscreen"
        private const val NOTIFICATION_ID_KEEP_ALIVE = 1001
        private const val NOTIFICATION_ID_FULLSCREEN = 1002
        private const val CHECK_INTERVAL_MS = 1500L

        /** 熄屏后的轮询间隔：只是保持服务活着，不需要 1.5 秒醒一次 */
        private const val SCREEN_OFF_INTERVAL_MS = 10_000L
        private const val MISS_THRESHOLD = 2
        private const val RELAUNCH_AFTER_REMOVE_MS = 1200L
        private const val FULL_SCREEN_NOTIFY_INTERVAL_MS = 60_000L
        private const val USER_EXIT_GRACE_MS = 8_000L
        private const val LAUNCH_COOLDOWN_MS = 6_000L

        /** 主动暂停守护的截止时间（elapsedRealtime）；0 表示不暂停 */
        @Volatile
        private var pausedUntilElapsed = 0L

        /** 用户主动关闭守护时为 true，此时 onDestroy 不再自启，避免“关不掉” */
        @Volatile
        private var userStopped = false

        /** 服务当前是否活着；避免每次 onResume 都重复 start/stop */
        @Volatile
        private var isRunning = false

        /** 用户要去系统设置等界面时调用，期间不抢前台 */
        fun pauseGuard(durationMs: Long) {
            pausedUntilElapsed = SystemClock.elapsedRealtime() + durationMs
            Log.i(TAG, "guard paused for ${durationMs}ms")
        }

        fun clearGuardPause() {
            if (pausedUntilElapsed != 0L) {
                pausedUntilElapsed = 0L
                Log.i(TAG, "guard pause cleared")
            }
        }

        fun startKeepAlive(context: Context) {
            userStopped = false
            // 已经在跑就别再 startForegroundService（每次 onResume 都会调到这里）
            if (isRunning) return
            val intent = Intent(context, KeepAliveService::class.java)
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (t: Throwable) {
                Log.w(TAG, "startForegroundService failed, fallback to startService", t)
                runCatching { context.startService(intent) }
            }
        }

        fun stopKeepAlive(context: Context) {
            userStopped = true
            // 电视版/手机版默认不开守护，服务根本没跑，不必每次都发一次 stopService
            if (!isRunning) return
            runCatching { context.stopService(Intent(context, KeepAliveService::class.java)) }
        }
    }
}