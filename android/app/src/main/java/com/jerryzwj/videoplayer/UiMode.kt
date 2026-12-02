package com.jerryzwj.videoplayer

import android.content.Context
import android.content.pm.PackageManager

/**
 * 界面模式：同一个包装在电视和手机上都要能用。
 *
 * - auto：有触屏且没有 Leanback（电视框架）→ 手机模式；否则电视模式
 * - tv：强制电视模式（遥控器焦点、横屏、隐藏系统栏）
 * - phone：强制手机模式（保留状态栏、内容留白收窄、列数减少）
 *
 * 两种模式共用同一套布局，只在间距、列数、系统栏行为上分档 ——
 * 不拆两套 UI，避免以后每改一处都要改两遍。
 */
object UiMode {
    const val AUTO = "auto"
    const val TV = "tv"
    const val PHONE = "phone"

    val MODES = listOf(AUTO, TV, PHONE)

    fun label(mode: String): String = when (mode) {
        TV -> "TV 遥控器模式"
        PHONE -> "手机触屏模式"
        else -> "自动识别"
    }

    /** 当前该用手机那一套排版吗 */
    fun isPhone(ctx: Context, mode: String): Boolean = when (mode) {
        PHONE -> true
        TV -> false
        else -> {
            val pm = ctx.packageManager
            val leanback = pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
            val touch = pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
            touch && !leanback
        }
    }

    /** 从本地设置读出来判定，省得每个调用点都传一遍 */
    fun isPhoneNow(ctx: Context): Boolean = isPhone(ctx, TvStore(ctx).uiMode)
}
