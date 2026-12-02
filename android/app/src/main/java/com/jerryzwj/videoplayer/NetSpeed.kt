package com.jerryzwj.videoplayer

import android.os.SystemClock
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.Source
import okio.buffer

/**
 * 播放网速：给播放器专用的 OkHttpClient 挂一个拦截器，
 * 数据读到多少字节就累加多少，每 500ms 采一次样算出瞬时速率。
 * 只统计播放器自己的流量，采集接口的请求不计进来。
 */
object NetSpeed {

    private var total = 0L
    private var lastTotal = 0L
    private var lastTs = 0L

    @Volatile
    var bytesPerSec: Long = 0
        private set

    fun add(n: Long) {
        synchronized(this) { total += n }
    }

    fun reset() {
        synchronized(this) {
            total = 0
            lastTotal = 0
            lastTs = 0
            bytesPerSec = 0
        }
    }

    /** 采样：间隔不到 300ms 直接返回上次结果，避免跳动 */
    fun sample(): Long {
        synchronized(this) {
            val now = SystemClock.elapsedRealtime()
            if (lastTs == 0L) {
                lastTs = now
                lastTotal = total
                bytesPerSec = 0
                return 0
            }
            val dt = now - lastTs
            if (dt < 300) return bytesPerSec
            bytesPerSec = ((total - lastTotal) * 1000L) / dt
            lastTotal = total
            lastTs = now
            return bytesPerSec
        }
    }

    fun text(bps: Long): String = when {
        bps <= 0 -> ""
        bps < 1024L -> bps.toString() + " B/s"
        bps < 1048576L -> String.format("%.1f KB/s", bps / 1024.0)
        else -> String.format("%.1f MB/s", bps / 1048576.0)
    }
}

/** 把响应体包一层，读到字节就报给 NetSpeed */
class SpeedInterceptor : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val resp = chain.proceed(chain.request())
        val body = resp.body ?: return resp
        return resp.newBuilder().body(object : ResponseBody() {
            override fun contentType(): MediaType? = body.contentType()
            override fun contentLength(): Long = body.contentLength()
            override fun source(): BufferedSource = MeterSource(body.source()).buffer()
        }).build()
    }

    private class MeterSource(delegate: Source) : ForwardingSource(delegate) {
        override fun read(sink: Buffer, byteCount: Long): Long {
            val n = super.read(sink, byteCount)
            if (n > 0) NetSpeed.add(n)
            return n
        }
    }
}
