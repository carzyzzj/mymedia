package com.cctv.tv

import android.app.Application
import coil.Coil
import coil.ImageLoader
import coil.memory.MemoryCache

/**
 * 全局 Coil 配置：频道台标都是几十 KB 的小图，默认内存缓存按进程堆的 25% 算，
 * 在 2GB 的电视盒子上会吃掉几十 MB。这里硬性压到 32MB。
 */
class CctvApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        AppForegroundState.register(this)
        Coil.setImageLoader(
            ImageLoader.Builder(this)
                .memoryCache {
                    MemoryCache.Builder(this)
                        .maxSizeBytes(MEMORY_CACHE_BYTES)
                        .build()
                }
                .crossfade(false)
                .build(),
        )
    }

    companion object {
        /** 频道台标内存缓存上限 */
        private const val MEMORY_CACHE_BYTES = 32 * 1024 * 1024
    }
}
