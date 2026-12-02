package com.jerryzwj.videoplayer

import android.app.Application

/**
 * 启动时把网络层定死：DNS 固定谷歌 8.8.8.8（8.8.4.4 兜底），界面上不再给切换入口。
 *
 * 不做任何自动切换、也不在网络变化时复位 —— 失败一律靠请求重试兜。
 */
class TvApp : Application() {

    override fun onCreate() {
        super.onCreate()
        try {
            Http.applyDns(Http.FIXED_MODE)
            Http.fallbackEnabled = false
            // 封面磁盘缓存：翻页回来不用重新下载
            ImageCache.init(this)
        } catch (e: Exception) {
        }
    }
}
