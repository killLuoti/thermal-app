package com.thermal.app

import android.app.Application

/**
 * Application：记录冷启动时刻（Application.onCreate）。
 * 主进程内通过 ThermalApplication.coldStartNanos 跨组件传递到首帧回调。
 */
class ThermalApplication : Application() {
    companion object {
        @Volatile
        var coldStartNanos: Long? = null
    }

    override fun onCreate() {
        super.onCreate()
        if (coldStartNanos == null) {
            coldStartNanos = System.nanoTime()
        }
    }
}
