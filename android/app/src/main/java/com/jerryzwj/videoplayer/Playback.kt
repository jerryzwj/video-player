package com.jerryzwj.videoplayer

import android.content.Context
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultAllocator

/**
 * 播放器的统一构建入口：缓冲档位 + 数据源。
 *
 * 缓冲分三档（设置页可切），默认「加大」：
 *   标准  8s 起播 / 30s 上限 / 32MB 缓冲池
 *   加大  15s 起播 / 60s 上限 / 64MB 缓冲池
 *   最大  30s 起播 / 120s 上限 / 128MB 缓冲池
 * 同时把单块内存粒度放大（128~512KB），减少碎片、少频繁分配。
 *
 * 数据源用 [DefaultDataSource] 包一层：http(s) 走 OkHttp（DNS 手动设置照旧生效），
 * content:// 走 ContentResolver —— 下载到本地的那一集才能在同一个播放器里直接播。
 */
object Playback {

    const val BUFFER_NORMAL = "normal"
    const val BUFFER_LARGE = "large"
    const val BUFFER_MAX = "max"

    val BUFFER_MODES = listOf(BUFFER_NORMAL, BUFFER_LARGE, BUFFER_MAX)

    /** 默认档位：用户要求加大缓冲，出厂就给「加大」 */
    const val BUFFER_DEFAULT = BUFFER_LARGE

    fun bufferLabel(mode: String): String = when (mode) {
        BUFFER_NORMAL -> "标准（4s 起播 · 30s · 32MB）"
        BUFFER_MAX -> "最大（30s 起播 · 120s · 128MB）"
        else -> "加大（15s 起播 · 60s · 64MB）"
    }

    fun bufferShort(mode: String): String = when (mode) {
        BUFFER_NORMAL -> "标准"
        BUFFER_MAX -> "最大"
        else -> "加大"
    }

    /** 倍速档位，播放器里点「倍速」弹这几项 */
    val SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 3f)

    fun speedLabel(v: Float): String = when (v) {
        0.5f -> "0.5×"
        0.75f -> "0.75×"
        1.25f -> "1.25×"
        1f -> "1.0×"
        else -> String.format("%.1f×", v)
    }

    /** 把任意存下来的值收拢到合法档位，避免老数据 / 脏数据把播放器搞崩 */
    fun normalizeSpeed(v: Float): Float {
        var best = 1f
        var gap = Float.MAX_VALUE
        for (s in SPEEDS) {
            val g = Math.abs(s - v)
            if (g < gap) {
                gap = g
                best = s
            }
        }
        return best
    }

    private class Spec(
        val minBuf: Int,
        val maxBuf: Int,
        val playback: Int,
        val rebuffer: Int,
        val poolMb: Int,
        val segKb: Int
    )

    private fun spec(mode: String): Spec = when (mode) {
        BUFFER_NORMAL -> Spec(4_000, 30_000, 1_200, 2_500, 32, 128)
        BUFFER_MAX -> Spec(30_000, 120_000, 2_500, 5_000, 128, 512)
        else -> Spec(15_000, 60_000, 2_000, 4_000, 64, 256)
    }

    fun build(context: Context, bufferMode: String): ExoPlayer {
        val s = spec(bufferMode)
        val load = DefaultLoadControl.Builder()
            .setAllocator(DefaultAllocator(true, s.segKb * 1024))
            .setBufferDurationsMs(s.minBuf, s.maxBuf, s.playback, s.rebuffer)
            .setTargetBufferBytes(s.poolMb * 1024 * 1024)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        val client = Http.okHttp.newBuilder().addInterceptor(SpeedInterceptor()).build()
        val http = OkHttpDataSource.Factory(client).setUserAgent(Http.UA)
        val ds = DefaultDataSource.Factory(context.applicationContext, http)

        return ExoPlayer.Builder(context)
            .setLoadControl(load)
            .setMediaSourceFactory(DefaultMediaSourceFactory(context).setDataSourceFactory(ds))
            .build()
    }
}