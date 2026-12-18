package com.jerryzwj.videoplayer

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/**
 * 设置页：整屏页面，不再用弹窗。后期要加功能（缓存清理、播放设置之类）
 * 往 [render] 里多挂一行就行，不用再挤弹窗列表。
 *
 * 改动会即时写 TvStore 并带回到首页：界面模式变了首页重建，DNS 变了首页重载。
 */
class SettingsActivity : ThemedActivity() {

    private lateinit var store: TvStore
    private lateinit var layItems: LinearLayout
    private lateinit var tvTip: TextView

    /** 远程源批量导入触发计数 */
    private var versionClicks = 0
    private var versionLastAt = 0L

    private val changes = Intent()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyOrientation()
        applyImmersive()
        setContentView(R.layout.activity_settings)
        applyPhonePadding()

        store = TvStore(this)
        layItems = findViewById(R.id.layItems)
        tvTip = findViewById(R.id.tvTip)
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun render() {
        layItems.removeAllViews()
        val (name, code) = AppInfo.version(this)
        val dir = SafDir.label(this)
        addRow("界面模式　" + UiMode.label(store.uiMode)) { showUiMode() }
        addRow("外观主题　" + AppTheme.label(store.themeMode)) { showTheme() }
        addRow("播放缓冲　" + Playback.bufferShort(store.bufferMode)) { showBuffer() }
        addRow("采集源　" + sourceSummary()) { openSources() }
        addRow("下载保存目录　" + (if (dir.isEmpty()) "未选择" else dir)) { pickDir() }
        addRow("检查更新　" + name) { UpdateFlow.check(this, manual = true) { msg -> tip(msg) } }
        addRow("项目主页　github.com/jerryzwj/video-player") { openRepo() }
        addRow("当前版本　" + name + "（" + code + "）") { onVersionTap() }
        layItems.post { layItems.getChildAt(0)?.requestFocus() }
    }

    private fun sourceSummary(): String {
        val n = store.sources.size
        return if (n > 0) "$n 个源" else "未添加"
    }

    private fun openSources() {
        startActivity(Intent(this, SourcesActivity::class.java))
    }

    /** 公开仓库链接：能开浏览器就开，不能就把地址显示出来自己抄 */
    private fun openRepo() {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(REPO_URL)))
            tip("已在浏览器打开项目主页")
        } catch (e: Exception) {
            tip("这台设备没有浏览器，地址：" + REPO_URL)
        }
    }

    private fun addRow(text: String, onClick: () -> Unit) {
        val t = TextView(this).apply {
            this.text = text
            textSize = 17f
            setTextColor(getColor(R.color.tv_text))
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(13), dp(16), dp(13))
            background = getDrawable(R.drawable.bg_dialog_row)
            isFocusable = true
            isClickable = true
            ellipsize = android.text.TextUtils.TruncateAt.END
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
            setOnClickListener { onClick() }
        }
        layItems.addView(t)
    }

    private fun showUiMode() {
        val modes = UiMode.MODES
        val idx = modes.indexOf(store.uiMode).coerceAtLeast(0)
        Dialogs.list(
            this,
            "界面模式（当前：" + UiMode.label(store.uiMode) + "）",
            modes.map { UiMode.label(it) },
            idx,
            "取消",
            onPick = { i ->
                val mode = modes[i]
                if (mode != store.uiMode) {
                    store.uiMode = mode
                    changes.putExtra("ui", true)
                    setResult(RESULT_OK, changes)
                    tip("已切到 " + UiMode.label(mode))
                    recreate()
                }
            }
        )
    }

    /** 浅色 / 深色 / 跟随系统，选完本页和首页一起重建 */
    private fun showTheme() {
        val modes = AppTheme.MODES
        val idx = modes.indexOf(store.themeMode).coerceAtLeast(0)
        Dialogs.list(
            this,
            "外观主题（当前：" + AppTheme.label(store.themeMode) + "）",
            modes.map { AppTheme.label(it) },
            idx,
            "取消",
            onPick = { i ->
                val mode = modes[i]
                if (mode != store.themeMode) {
                    store.themeMode = mode
                    changes.putExtra("theme", true)
                    setResult(RESULT_OK, changes)
                    tip("已切到 " + AppTheme.label(mode))
                    recreate()
                }
            }
        )
    }

    /** 播放缓冲档位：缓冲时长 + 内存池一起变，下次打开播放器生效 */
    private fun showBuffer() {
        val modes = Playback.BUFFER_MODES
        val idx = modes.indexOf(store.bufferMode).coerceAtLeast(0)
        Dialogs.list(
            this,
            "播放缓冲（当前：" + Playback.bufferShort(store.bufferMode) + "）\n缓冲越大越抗卡顿，也越占内存",
            modes.map { Playback.bufferLabel(it) },
            idx,
            "取消",
            onPick = { i ->
                val mode = modes[i]
                store.bufferMode = mode
                tip("缓冲已设为 " + Playback.bufferLabel(mode) + "，重新打开播放器生效")
            }
        )
    }

    /** 触发远程清单批量导入本机 */
    private fun onVersionTap() {
        val now = SystemClock.elapsedRealtime()
        if (now - versionLastAt > 1500L) versionClicks = 0
        versionLastAt = now
        versionClicks++
        if (versionClicks >= 5) {
            versionClicks = 0
            importRemoteSources()
        }
    }

    /**
     * 下载远程源清单并入本地：只导当前快照，不记订阅地址。
     * 去重口径：地址相同跳过；名称相同但地址不同也跳过，保留本地已有源
     * （本地可能被改过名、测过速，远程批量不覆盖）。
     */
    private fun importRemoteSources() {
        val holder = Dialogs.progress(this, "导入远程源清单…", "取消") {
            // 取消只关弹窗，线程仍跑完
        }
        Thread {
            val parsed = try {
                Api.parseSources(Net.text(REMOTE_SOURCE_URL))
            } catch (e: Exception) {
                emptyList()
            }
            runOnUiThread {
                holder.dlg.dismiss()
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (parsed.isEmpty()) {
                    tip("远程清单没解析出可用源：链接不通或格式不对")
                    return@runOnUiThread
                }
                val list = store.sources.toMutableList()
                val existUrl = list.map { it.url }.toMutableSet()
                val existName = list.map { it.name }.toMutableSet()
                var dupUrl = 0
                var dupName = 0
                for (s in parsed) {
                    when {
                        existUrl.contains(s.url) -> dupUrl++
                        existName.contains(s.name) -> dupName++
                        else -> {
                            existUrl.add(s.url)
                            existName.add(s.name)
                            list.add(s)
                        }
                    }
                }
                store.sources = list
                render()
                val added = parsed.size - dupUrl - dupName
                val sb = StringBuilder("已导入 $added 条远程源")
                if (dupUrl > 0) sb.append("；跳过地址重复 $dupUrl 条")
                if (dupName > 0) sb.append("；同名保留本地 $dupName 条")
                tip(sb.toString())
            }
        }.start()
    }

    private fun pickDir() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            addFlags(Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(i, REQ_DIR)
        } catch (e: Exception) {
            tip("这台设备没有文件选择器，选不了目录")
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_DIR) return
        val u = data?.data
        if (resultCode == RESULT_OK && u != null) {
            SafDir.keepPermission(this, u)
            SafDir.save(this, u)
            tip("保存目录已切到：" + SafDir.label(this))
            render()
        }
    }

    private fun tip(msg: String) {
        if (msg.isEmpty()) return
        tvTip.text = msg
        tvTip.visibility = View.VISIBLE
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val REQ_DIR = 31

        /** 公开仓库地址：版本更新、源码都在这里 */
        const val REPO_URL = "https://github.com/jerryzwj/video-player"

        /** 内部批量导入的远程源清单（JSON 快照） */
        private const val REMOTE_SOURCE_URL = "https://cj.winjun.qzz.io"
    }
}
