package com.jerryzwj.videoplayer

import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView

/**
 * 采集源管理。本应用不内置任何源，列表里全部是用户自己添加、保存在本机的源。
 *
 * 右上「添加」弹窗选：手填单条，或粘贴 GitHub JSON 清单批量导入（只导当前快照，不记订阅地址）。
 * 每条源可点选切换，右侧「修改」改名称/地址，「删除」移除；「测速」测连通与取分类能力。
 */
class SourcesActivity : ThemedActivity() {

    private lateinit var store: TvStore
    private lateinit var layList: LinearLayout
    private lateinit var tvTip: TextView

    /** url → 这一行的测速结果控件。页面重建时整个换掉，测速回调按 url 找回当前那一行，不会写丢 */
    private val speedCells = HashMap<String, SpeedCell>()

    /** 正在整体测速，避免重复点顶部按钮 */
    private var testing = false

    /** 这一页里的列表是否按测速结果排过（测完自动开，重进页面恢复默认顺序） */
    private var sortedBySpeed = false

    private class SpeedCell(val box: LinearLayout, val bar: ProgressBar, val tv: TextView)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyOrientation()
        applyImmersive()
        setContentView(R.layout.activity_sources)
        applyPhonePadding()

        store = TvStore(this)
        layList = findViewById(R.id.layList)
        tvTip = findViewById(R.id.tvTip)

        findViewById<TextView>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<TextView>(R.id.btnAdd).setOnClickListener { showAddMenu() }
        findViewById<TextView>(R.id.btnSpeedAll).setOnClickListener { testAll() }
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun render() {
        layList.removeAllViews()
        speedCells.clear()
        addInfoRow()
        val list = store.sources.toMutableList()
        if (sortedBySpeed) list.sortBy { SpeedTest.orderKey(store.speed(it.url)) }
        list.forEach { addRow(it.name, it.url) }
        if (list.isEmpty()) {
            val t = TextView(this).apply {
                text = "还没有源。点右上「添加」手填单条，或导入 JSON 清单。"
                textSize = 14f
                setTextColor(getColor(R.color.tv_text_sub))
                setPadding(dp(4), dp(10), dp(4), dp(10))
            }
            layList.addView(t)
        }
    }

    /** 信息获取源：不参与播放，只是给个找接口地址的地方。点一下用浏览器打开。 */
    private fun addInfoRow() {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(12), dp(10))
            background = getDrawable(R.drawable.bg_dialog_row)
            isFocusable = true
            isClickable = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
            setOnClickListener { openInfo() }
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        col.addView(TextView(this).apply {
            text = "信息获取源 · 影视站长圈"
            textSize = 16f
            setTextColor(getColor(R.color.tv_text))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        col.addView(TextView(this).apply {
            text = "www.yszzq.com　去这里找采集接口地址"
            textSize = 12f
            setTextColor(getColor(R.color.tv_text_sub))
            maxLines = 1
            setPadding(0, dp(3), 0, 0)
        })
        row.addView(col)
        row.addView(TextView(this).apply {
            text = "打开"
            textSize = 14f
            setTextColor(getColor(R.color.tv_text))
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(7), dp(14), dp(7))
            background = getDrawable(R.drawable.bg_dialog_btn)
            isFocusable = true
            isClickable = true
            setOnClickListener { openInfo() }
        })
        layList.addView(row)
    }

    private fun openInfo() {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(INFO_URL)))
            tip("已在浏览器打开影视站长圈，去「采集资源」页复制接口地址")
        } catch (e: Exception) {
            tip("这台设备没有浏览器，地址：" + INFO_URL)
        }
    }

    private fun addRow(name: String, url: String) {
        val inUse = store.currentUrl == url

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(12), dp(10))
            background = getDrawable(R.drawable.bg_dialog_row)
            isFocusable = true
            isClickable = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
            setOnClickListener { use(name, url) }
        }

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        col.addView(TextView(this).apply {
            text = name
            textSize = 16f
            setTextColor(getColor(R.color.tv_text))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        col.addView(TextView(this).apply {
            text = url
            textSize = 12f
            setTextColor(getColor(R.color.tv_text_sub))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
            setPadding(0, dp(3), 0, 0)
        })
        row.addView(col)

        if (inUse) {
            row.addView(TextView(this).apply {
                text = "使用中"
                textSize = 12f
                setTextColor(getColor(R.color.tv_accent))
                setPadding(dp(10), 0, dp(4), 0)
            })
        }

        val cell = buildSpeedCell()
        speedCells[url] = cell
        row.addView(cell.box)

        row.addView(TextView(this).apply {
            text = "修改"
            textSize = 14f
            setTextColor(getColor(R.color.tv_text))
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(7), dp(14), dp(7))
            background = getDrawable(R.drawable.bg_dialog_btn)
            isFocusable = true
            isClickable = true
            setOnClickListener { editSource(name, url) }
        })
        row.addView(TextView(this).apply {
            text = "删除"
            textSize = 14f
            setTextColor(getColor(R.color.tv_text))
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(7), dp(14), dp(7))
            background = getDrawable(R.drawable.bg_dialog_btn)
            isFocusable = true
            isClickable = true
            setOnClickListener { del(name, url) }
        })

        layList.addView(row)
        paintSpeed(url)
    }

    private fun buildSpeedCell(): SpeedCell {
        val tv = TextView(this).apply {
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(getColor(R.color.tv_text))
        }
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleSmall).apply {
            visibility = View.GONE
            indeterminateTintList = ColorStateList.valueOf(getColor(R.color.tv_text_sub))
            layoutParams = LinearLayout.LayoutParams(dp(14), dp(14)).apply { marginEnd = dp(5) }
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(10), 0, dp(4), 0)
            minimumWidth = dp(78)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(8) }
            addView(bar)
            addView(tv)
        }
        return SpeedCell(box, bar, tv)
    }

    private fun paintSpeed(url: String) {
        val cell = speedCells[url] ?: return
        if (SpeedTest.isRunning(url)) {
            cell.bar.visibility = View.VISIBLE
            cell.tv.text = "测速中"
            cell.tv.setTextColor(getColor(R.color.tv_text_sub))
            return
        }
        cell.bar.visibility = View.GONE
        val ms = store.speed(url)
        cell.tv.text = SpeedTest.label(ms)
        // 没测过不套 SpeedTest 那套硬编码白灰：浅色主题下那是一块白字打在白卡上
        cell.tv.setTextColor(
            if (ms == SpeedTest.UNKNOWN) getColor(R.color.tv_text_sub)
            else SpeedTest.colorOf(ms).toInt()
        )
    }

    private fun testAll() {
        if (testing) {
            tip("正在测速，稍等一下")
            return
        }
        val todo = store.sources.map { it.url }
            .filter { it.isNotEmpty() && speedCells.containsKey(it) && !SpeedTest.isRunning(it) }
        if (todo.isEmpty()) {
            tip("没有要测的源")
            return
        }
        testing = true
        tip("正在测速，共 " + todo.size + " 条；数字越小越快，结果会保留")
        SpeedTest.testBatch(
            todo,
            onRunning = { url ->
                runOnUiThread { if (!isFinishing) paintSpeed(url) }
            },
            onOne = { url, ms ->
                store.saveSpeed(url, ms)
                runOnUiThread { if (!isFinishing && !isDestroyed) paintSpeed(url) }
            },
            onAllDone = { total, unusable ->
                runOnUiThread {
                    testing = false
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (total > 0) {
                        sortedBySpeed = true
                        render()
                    }
                    if (unusable > 0) {
                        tip("测速完成：共 " + total + " 条，" + unusable + " 条不可用，已按延迟排序；结果已保存")
                    } else {
                        tip("测速完成：共 " + total + " 条，全部可取到分类，已按延迟排序；结果已保存")
                    }
                }
            }
        )
    }

    /** 添加方式选择：手填单条 / 导入 JSON 集合清单 */
    private fun showAddMenu() {
        Dialogs.list(
            this,
            "添加采集源",
            listOf("单个源（手填名称和接口）", "导入集合清单（GitHub JSON 链接）"),
            -1,
            "取消",
            onPick = { which ->
                if (which == 0) showSingleDialog() else showCollectionDialog()
            }
        )
    }

    /** 单条源：名称可空（默认取域名），接口地址必填 */
    private fun showSingleDialog(defaultName: String = "", defaultUrl: String = "") {
        Dialogs.input(
            this,
            "添加单个源",
            listOf(
                Dialogs.InputField("名称（可空，默认用域名）", defaultName),
                Dialogs.InputField("接口地址，如 https://xxx.com/api.php/provide/vod", defaultUrl, uri = true)
            ),
            positive = "添加"
        ) { values ->
            val name = values.getOrNull(0).orEmpty()
            val raw = values.getOrNull(1).orEmpty()
            addSingle(name, raw)
        }
    }

    private fun addSingle(name: String, raw: String) {
        if (raw.isEmpty()) {
            tip("接口地址不能为空，例如 https://xxx.com/api.php/provide/vod")
            return
        }
        val url = normalizeUrl(raw)
        val list = store.sources.toMutableList()
        if (list.any { it.url == url }) {
            tip("这个地址已经加过了")
            return
        }
        val finalName = name.ifEmpty { hostOf(url) }
        list.add(Api.Source(finalName, url))
        store.sources = list
        tip("已添加「$finalName」，点它即可切换")
        render()
    }

    /** 集合清单：粘贴 JSON 链接，后台拉取解析后批量导入，只导当前快照 */
    private fun showCollectionDialog() {
        Dialogs.input(
            this,
            "导入集合清单",
            listOf(Dialogs.InputField("JSON 清单链接，如 GitHub raw 地址", "", uri = true)),
            positive = "导入"
        ) { values ->
            val raw = values.getOrNull(0).orEmpty()
            if (raw.isEmpty()) {
                tip("清单链接不能为空")
                return@input
            }
            importCollection(normalizeUrl(raw))
        }
    }

    private fun importCollection(url: String) {
        val holder = Dialogs.progress(this, "正在导入清单…", "取消") {
            // 取消只关弹窗，线程仍会跑完；回来后按页面状态决定是否刷新
        }
        Thread {
            val parsed = try {
                Api.parseSources(Net.text(url))
            } catch (e: Exception) {
                emptyList()
            }
            runOnUiThread {
                holder.dlg.dismiss()
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (parsed.isEmpty()) {
                    tip("清单没解析出可用源：链接不通或格式不对（需 {\"sources\":[{\"name\",\"url\"}]}）")
                    return@runOnUiThread
                }
                val list = store.sources.toMutableList()
                val existing = list.map { it.url }.toMutableSet()
                var skipped = 0
                for (s in parsed) {
                    if (existing.contains(s.url)) {
                        skipped++
                        continue
                    }
                    existing.add(s.url)
                    list.add(s)
                }
                store.sources = list
                val added = parsed.size - skipped
                tip("成功导入 $added 条" + if (skipped > 0) "，跳过 $skipped 条重复" else "")
                render()
            }
        }.start()
    }

    /** 修改已有源：回显原名称/地址，保存时排除自身再去重；正在用的源同步当前选中 */
    private fun editSource(oldName: String, oldUrl: String) {
        Dialogs.input(
            this,
            "修改源",
            listOf(
                Dialogs.InputField("名称（可空，默认用域名）", oldName),
                Dialogs.InputField("接口地址", oldUrl, uri = true)
            ),
            positive = "保存"
        ) { values ->
            val name = values.getOrNull(0).orEmpty()
            val raw = values.getOrNull(1).orEmpty()
            if (raw.isEmpty()) {
                tip("接口地址不能为空")
                return@input
            }
            val newUrl = normalizeUrl(raw)
            val list = store.sources.toMutableList()
            if (list.any { it.url == newUrl && it.url != oldUrl }) {
                tip("这个地址已经被其它源占用了")
                return@input
            }
            val idx = list.indexOfFirst { it.url == oldUrl }
            if (idx < 0) return@input
            val finalName = name.ifEmpty { hostOf(newUrl) }
            list[idx] = Api.Source(finalName, newUrl)
            store.sources = list
            if (store.currentUrl == oldUrl) {
                store.currentUrl = newUrl
                store.currentName = finalName
            }
            tip("已保存「$finalName」")
            render()
        }
    }

    private fun del(name: String, url: String) {
        val list = store.sources.toMutableList()
        list.removeAll { it.url == url }
        store.sources = list
        if (store.currentUrl == url) {
            store.currentUrl = ""
            store.currentName = ""
        }
        tip("已删除「$name」")
        render()
    }

    private fun use(name: String, url: String) {
        store.currentUrl = url
        store.currentName = name
        tip("已切到「$name」，回首页会重新加载")
        render()
    }

    private fun normalizeUrl(raw: String): String =
        if (raw.startsWith("http://") || raw.startsWith("https://")) raw else "https://$raw"

    private fun hostOf(url: String): String = try {
        java.net.URI(url).host.orEmpty().ifEmpty { "自定义源" }
    } catch (e: Exception) {
        "自定义源"
    }

    private fun tip(msg: String) {
        if (msg.isEmpty()) return
        tvTip.text = msg
        tvTip.visibility = View.VISIBLE
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        /** 信息获取源：「影视站长圈」，整理各家影视 CMS 采集网，去那里抄接口地址 */
        private const val INFO_URL = "https://www.yszzq.com/"
    }
}
