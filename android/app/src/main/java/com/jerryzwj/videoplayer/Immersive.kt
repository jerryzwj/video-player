package com.jerryzwj.videoplayer

import android.app.Activity
import android.content.pm.ActivityInfo
import android.os.Build
import android.view.ViewGroup
import android.view.WindowManager
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * 屏幕方向：TV 模式必须横屏（遥控器 + 电视），手机模式走竖屏，
 * 首页是竖版海报网格，竖着拿才是手机的样子。
 */
fun Activity.applyOrientation() {
    requestedOrientation = if (UiMode.isPhoneNow(this)) {
        ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    } else {
        ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
    }
}

/**
 * 全屏沉浸：隐藏状态栏 + 导航栏，并且把内容铺到刘海区。
 * 手机横屏时左右那两条黑边，就是刘海（挖孔）区域没被内容占用造成的；
 * 只写 windowFullscreen 是铺不过去的，必须关掉「按系统栏留白」再设 cutout 模式。
 *
 * 手机模式下不走这一套：状态栏留着（能看到时间电量、下拉通知），
 * 内容正常避让系统栏，手指从边缘滑回桌面也符合手机习惯。
 */
fun Activity.applyImmersive(force: Boolean = false) {
    // 刘海（挖孔）区域一律铺满：横屏时左右那两条黑边就是这里没设短边模式造成的。
    // 手机模式也要设 —— 状态栏照常留着，只是左右不再留黑条。
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }
    if (!force && UiMode.isPhoneNow(this)) {
        // 主题里写了 windowFullscreen，手机模式要把它清掉状态栏才回得来
        window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        window.statusBarColor = getColor(R.color.tv_bg)
        window.navigationBarColor = getColor(R.color.tv_bg)
        WindowCompat.setDecorFitsSystemWindows(window, true)
        // 状态栏 / 导航栏跟着主题走：浅色底用深色图标，深色底用浅色图标，否则图标看不见
        val dark = AppTheme.isDark(this)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            show(WindowInsetsCompat.Type.systemBars())
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
        return
    }
    WindowCompat.setDecorFitsSystemWindows(window, false)
    WindowInsetsControllerCompat(window, window.decorView).apply {
        hide(WindowInsetsCompat.Type.systemBars())
        // 手指从边缘滑一下可以临时调出系统栏，几秒后自动收回
        systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }
}

/**
 * 手机模式下把内容的留白收窄。
 *
 * TV 布局的留白写在页面内部那层 LinearLayout 上（32dp / 40dp），
 * 所以必须改那一层 —— 改外层 FrameLayout 只会再叠一层，内容反而更窄，卡片被挤得更小。
 */
fun Activity.applyPhonePadding() {
    if (!UiMode.isPhoneNow(this)) return
    val root = findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as? ViewGroup ?: return
    val inner = (if (root.childCount > 0) root.getChildAt(0) else null) as? ViewGroup ?: root
    val h = (14 * resources.displayMetrics.density).toInt()
    val v = (8 * resources.displayMetrics.density).toInt()
    inner.setPadding(h, v, h, v)
}
