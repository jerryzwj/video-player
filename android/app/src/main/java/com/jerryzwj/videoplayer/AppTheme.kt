package com.jerryzwj.videoplayer

import android.app.Activity
import android.content.Context
import android.content.res.Configuration

/**
 * 主题：跟随系统 / 浅色 / 深色。
 *
 * 实现方式不走 AppCompat，直接给每个页面注入一份带 uiMode 的 Configuration，
 * 于是 values/colors.xml（浅色）和 values-night/colors.xml（深色）会自动切换，
 * 布局和 drawable 里全是 @color 引用，一行都不用改。
 */
object AppTheme {
    const val AUTO = "auto"
    const val LIGHT = "light"
    const val DARK = "dark"

    val MODES = listOf(AUTO, LIGHT, DARK)

    fun label(mode: String): String = when (mode) {
        LIGHT -> "浅色"
        DARK -> "深色"
        else -> "跟随系统"
    }

    /** 当前该用深色资源吗 */
    fun isDark(ctx: Context): Boolean = when (TvStore(ctx.applicationContext).themeMode) {
        LIGHT -> false
        DARK -> true
        // 跟随系统：用系统配置里的夜间标记，而不是本页已经被改写过的那份
        else -> (ctx.applicationContext.resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }

    /** 按当前主题算出资源配置，交给各页面在 attachBaseContext 里套用 */
    fun configFor(base: Context): Configuration {
        val cfg = Configuration(base.resources.configuration)
        val mask = Configuration.UI_MODE_NIGHT_MASK
        val night = if (isDark(base)) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        cfg.uiMode = (cfg.uiMode and mask.inv()) or night
        return cfg
    }
}

/**
 * 所有页面的公共基类：把主题配置注入资源，values-night 才会生效。
 *
 * 必须在 attachBaseContext 里做 —— onCreate 之后再改已经晚于资源加载，
 * 会抛 "Cannot call this method after resources have been retrieved"。
 */
open class ThemedActivity : Activity() {

    /** 本页创建时用的是哪个主题档；从设置页回来对不上就重建一次 */
    private var applied: String? = null

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase.createConfigurationContext(AppTheme.configFor(newBase)))
        applied = TvStore(newBase.applicationContext).themeMode
    }

    override fun onResume() {
        super.onResume()
        if (applied != TvStore(applicationContext).themeMode) recreate()
    }
}