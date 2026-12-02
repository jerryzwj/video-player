package com.jerryzwj.videoplayer

import android.content.Context
import android.os.Build

/** 取本机安装的版本信息（设置页用来显示「当前版本」） */
object AppInfo {
    fun version(ctx: Context): Pair<String, Int> = try {
        val pm = ctx.packageManager
        @Suppress("DEPRECATION")
        val pi = pm.getPackageInfo(ctx.packageName, 0)
        val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pi.longVersionCode.toInt()
        } else {
            @Suppress("DEPRECATION")
            pi.versionCode
        }
        Pair(pi.versionName ?: "", code)
    } catch (e: Exception) {
        Pair("", 0)
    }
}
