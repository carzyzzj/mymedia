package com.cctv.tv

import android.app.Activity
import android.app.Application
import android.os.Bundle

/**
 * 进程内前台状态。守护服务靠它判断"我们是不是正被看着"，
 * 不需要任何额外权限，也不受 getRunningTasks 在 API 21+ 的限制影响。
 */
object AppForegroundState {

    @Volatile
    var isActivityResumed: Boolean = false
        private set

    /** 最近一次进入前台的时间（elapsedRealtime），0 表示从没在前台过 */
    @Volatile
    var lastForegroundAtElapsed: Long = 0L
        private set

    /** 用户主动退出（按返回退出 / 关掉界面）的时间点，守护服务会短时间避让 */
    @Volatile
    var lastUserExitAtElapsed: Long = 0L

    private var startedCount = 0
    private var resumedCount = 0

    fun register(application: Application) {
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                startedCount++
            }

            override fun onActivityResumed(activity: Activity) {
                resumedCount++
                isActivityResumed = true
                lastForegroundAtElapsed = android.os.SystemClock.elapsedRealtime()
            }

            override fun onActivityPaused(activity: Activity) {
                resumedCount = (resumedCount - 1).coerceAtLeast(0)
                if (resumedCount == 0) {
                    isActivityResumed = false
                }
            }

            override fun onActivityStopped(activity: Activity) {
                startedCount = (startedCount - 1).coerceAtLeast(0)
                if (startedCount == 0) {
                    isActivityResumed = false
                }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }
}