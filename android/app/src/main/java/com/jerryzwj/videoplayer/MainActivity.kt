package com.jerryzwj.videoplayer

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * 浏览页：顶部 源 / 搜索 / DNS，分类横条，剧集网格。
 * 全部交互只靠遥控器方向键 + 确定键。
 */
class MainActivity : ThemedActivity() {

    private lateinit var store: TvStore
    private lateinit var tvSource: TextView
    private lateinit var tvTip: TextView
    /** 列表底部那行：正在加载更多 / 到底了 / 更多加载失败点这里重试 */
    private lateinit var tvFooter: TextView
    private lateinit var rvCats: RecyclerView
    private lateinit var rvDramas: RecyclerView
    /** 列表中央的状态层：转圈 / 失败文案 / 刷新按钮 */
    private lateinit var layState: LinearLayout
    private lateinit var pbHome: ProgressBar
    private lateinit var tvState: TextView
    private lateinit var btnStateRetry: TextView

    private var sources: List<Api.Source> = emptyList()
    private var curApi = ""
    private var curTid = ""
    private var keyword = ""
    private var allCats: List<Api.Cat> = emptyList()
    private val items = ArrayList<Api.Drama>()
    private var page = 1
    private var pageCount = 1
    private var loading = false
    /** 首页同一个源还能重试几次（网络抽风先重试，别急着弹窗；换源一律由用户手动点） */
    private var reloadLeft = 4
    private var catAdapter: CatAdapter? = null
    private var dramaAdapter: DramaAdapter? = null
    private var retryDlg: AlertDialog? = null
    private lateinit var btnDownEntry: TextView

    /** onCreate 里实际采用的版式（true = 手机版）；和当前设置不一致就重建，保证主页跟着切 */
    private var appliedPhone = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 桌面图标再次拉起时，若栈底已有主页根实例（中间压着详情页等），
        // 本次是重复压上来的根：直接关掉，露出栈顶原来的页面，而不是把详情页盖住。
        if (isDuplicateRootRelaunch()) {
            finish()
            return
        }
        applyOrientation()
        applyImmersive()
        store = TvStore(this)
        TvDown.init(this)
        // DNS 固定谷歌 8.8.8.8，界面上不再给切换入口
        Http.applyDns(Http.FIXED_MODE)
        setContentView(
            if (UiMode.isPhoneNow(this)) R.layout.activity_main_phone else R.layout.activity_main
        )
        // 记下当时用的是哪套版式：设置里手动切了 TV / 手机模式，回来对不上就整页重建
        appliedPhone = UiMode.isPhoneNow(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        tvSource = findViewById(R.id.tvSource)
        tvTip = findViewById(R.id.tvTip)
        tvFooter = findViewById(R.id.tvFooter)
        tvFooter.setOnClickListener {
            // 更多加载失败后点这行重试；到底了就不用点了
            if (!loading && page < pageCount) load(page + 1)
        }
        rvCats = findViewById(R.id.rvCats)
        rvDramas = findViewById(R.id.rvDramas)
        layState = findViewById(R.id.layState)
        pbHome = findViewById(R.id.pbHome)
        tvState = findViewById(R.id.tvState)
        btnStateRetry = findViewById(R.id.btnStateRetry)
        btnStateRetry.setOnClickListener {
            if (!loading) {
                reloadLeft = 4
                page = 1
                load(1)
            }
        }

        // 连不上时那行小字可直接点：手机上一点就重新拉，免得去找刷新入口
        tvTip.isClickable = true
        tvTip.setOnClickListener {
            if (!loading) {
                reloadLeft = 4
                page = 1
                load(1)
            }
        }

        rvCats.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        // 列数按屏幕宽度算：手机横屏 3 列，1080p 电视 4 列，卡片宽度均分，不会挤在一起
        rvDramas.layoutManager = GridLayoutManager(this, cardSpan())
        rvDramas.itemAnimator = null

        val btnSource = findViewById<TextView>(R.id.btnSource)
        val btnSearch = findViewById<TextView>(R.id.btnSearch)
        val btnMore = findViewById<TextView>(R.id.btnMore)
        val btnFav = findViewById<TextView>(R.id.btnFav)
        val btnHistory = findViewById<TextView>(R.id.btnHistory)
        btnDownEntry = findViewById(R.id.btnDown)
        btnSource.setOnClickListener { showSourcePicker() }
        btnSearch.setOnClickListener { openSearch() }
        btnMore.setOnClickListener { openSettings() }
        btnFav.setOnClickListener { openShelf("fav") }
        btnHistory.setOnClickListener { openShelf("history") }
        btnDownEntry.setOnClickListener { openDownloads() }

        // 上下方向键的走法显式指定，遥控器上不会乱跳
        btnSource.nextFocusDownId = R.id.btnFav
        btnSearch.nextFocusDownId = R.id.btnFav
        btnMore.nextFocusDownId = R.id.btnFav
        btnFav.nextFocusDownId = R.id.rvDramas
        btnHistory.nextFocusDownId = R.id.rvDramas
        btnDownEntry.nextFocusDownId = R.id.rvDramas
        rvCats.nextFocusUpId = R.id.btnDown
        rvCats.nextFocusDownId = R.id.rvDramas
        rvDramas.nextFocusUpId = R.id.rvCats

        start()
        // 起来稳了再查一次更新，别跟首屏加载抢带宽
        rvDramas.postDelayed({
            if (!isFinishing) UpdateFlow.check(this, manual = false) { msg ->
                // 只在有话说的时候写提示；没消息时不要动提示行，
                // 否则会把「连不上服务器」这类失败提示顺手擦掉，界面看着就一片空白
                if (msg.isNotEmpty()) tip(msg)
            }
        }, 1500)
    }

    /**
     * 是否为「重复压根」：任务栈底已经是主页根，且任务里不止一个页面
     * （中间压着详情/搜索等），本次被桌面图标再次拉起的 Main 是压在栈顶的重复实例。
     */
    private fun isDuplicateRootRelaunch(): Boolean = try {
        val am = getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager
        val task = am.getRunningTasks(1).firstOrNull()
        val base = task?.baseActivity
        base?.className == MainActivity::class.java.name && (task?.numActivities ?: 1) > 1
    } catch (e: Exception) {
        false
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun cardSpan(): Int {
        // 按屏幕宽度定列数：手机竖屏 3 列、1080p 电视 4~5 列、4K 6 列
        val w = resources.configuration.screenWidthDp
        if (UiMode.isPhoneNow(this)) {
            return when {
                w >= 900 -> 5
                w >= 600 -> 4
                else -> 3
            }
        }
        return when {
            w >= 1200 -> 6
            w >= 880 -> 5
            w >= 620 -> 4
            else -> 3
        }
    }

    private fun start() {
        sources = buildSources()
        pickAndSwitch(store.currentUrl)
    }

    /** 当前可用的源清单：只列用户自己添加并保存在本机的源。 */
    private fun buildSources(): List<Api.Source> =
        store.sources.filter { it.url.isNotEmpty() }.distinctBy { it.url }

    private fun pickAndSwitch(preferUrl: String) {
        val pick = sources.firstOrNull { it.url == preferUrl } ?: sources.firstOrNull()
        if (pick == null) {
            showNoSource()
            return
        }
        switchTo(pick)
    }

    /** 一条源都还没加：空状态引导去源页添加，不发任何网络请求 */
    private fun showNoSource() {
        curApi = ""
        items.clear()
        dramaAdapter = null
        rvDramas.adapter = null
        hideFooter()
        btnStateRetry.text = "去添加源"
        btnStateRetry.setOnClickListener {
            startActivity(Intent(this, SourcesActivity::class.java))
        }
        showState("还没有采集源\n本应用不内置任何影视资源，源由你自行添加、自负其责", false, true)
    }

    private fun switchTo(s: Api.Source) {
        reloadLeft = 4
        curApi = s.url
        store.currentUrl = s.url
        store.currentName = s.name
        btnStateRetry.text = "刷新"
        btnStateRetry.setOnClickListener {
            if (!loading) {
                reloadLeft = 4
                page = 1
                load(1)
            }
        }
        tvSource.text = s.name
        curTid = ""
        keyword = ""
        page = 1
        pageCount = 1
        allCats = emptyList()
        items.clear()
        catAdapter?.setSelected("")
        dramaAdapter = null
        rvDramas.adapter = null
        hideFooter()
        // 先用上次缓存把这一屏填上（分类 + 首页列表），网络请求在后台跑，回来再覆盖
        renderCache(s.url)
        loadCats(s.url)
        load(1)
    }

    /** 上次同一源加载成功时的分类和首页列表：先把界面填满，别一进来就是空白 */
    private fun renderCache(url: String) {
        val cats = Api.parseCats(store.catsCache(url))
        if (cats.isNotEmpty()) {
            allCats = cats
            renderCats(cats)
        }
        val cached = Api.parseCachedList(store.homeCache(url)) ?: return
        if (cached.items.isEmpty()) return
        items.addAll(cached.items)
        pageCount = cached.pageCount
        ensureDramaAdapter()
        dramaAdapter?.notifyDataSetChanged()
        hideState()
    }

    private fun loadCats(url: String) {
        Thread {
            // 取不到就再试一次：瞬时抖动比真挂掉常见
            var raw = ""
            for (attempt in 1..2) {
                raw = try {
                    Api.catsRaw(url)
                } catch (e: Exception) {
                    ""
                }
                if (raw.isNotEmpty()) break
            }
            if (raw.isNotEmpty()) store.saveCatsCache(url, raw)
            val cats = if (raw.isNotEmpty()) {
                Api.parseCats(raw)
            } else {
                // 接口这次抽风：用上次缓存下来的分类表顶上，别让分类条整个消失
                Api.parseCats(store.catsCache(url))
            }
            runOnUiThread {
                if (isFinishing || curApi != url) return@runOnUiThread
                if (cats.isNotEmpty()) {
                    allCats = cats
                    renderCats(cats)
                } else {
                    // 连缓存都没有：至少渲染出「全部」，保住分类条的位置
                    renderCats(emptyList())
                    tip("分类没取到，先按「全部」浏览，稍后重新按一下分类条")
                }
            }
        }.start()
    }

    private fun load(pg: Int) {
        if (curApi.isEmpty() || loading) return
        loading = true
        if (pg == 1) {
            // 先不动列表：有缓存就先让缓存留着，避免「清空→空白→慢慢填」的闪屏
            showState(if (items.isEmpty()) "正在加载…" else "正在刷新…", true, false)
        } else {
            // 上滑加载下一页：底部得有反应，不然看着像没有后续内容了
            showFooter("正在加载更多…")
        }
        val api = curApi
        val tid = curTid
        val kw = keyword
        Thread {
            val r = try {
                Result.success(Api.list(api, pg, tid, kw))
            } catch (e: Exception) {
                Result.failure(e)
            }
            runOnUiThread { if (!isFinishing) onLoaded(pg, r) }
        }.start()
    }

    private fun onLoaded(pg: Int, r: Result<Api.ListResult>) {
        loading = false
        val res = r.getOrNull()
        if (res == null) {
            val why = r.exceptionOrNull()?.message.orEmpty()
            // 只对同一个源重试，不自动换源 —— 换哪个源由用户自己点「换源」决定。
            // 多数「加载失败」只是网络一时抽风，先把手上的重试额度用完。
            if (pg == 1 && reloadLeft > 0) {
                reloadLeft--
                val nth = 5 - reloadLeft
                showState("没连上，正在重试…（第 $nth 次）", true, false)
                rvDramas.postDelayed({
                    if (!isFinishing && !loading) load(1)
                }, 1200L * nth)
                return
            }
            val friendly = if (why.contains("Failed to connect") || why.contains("timed out") ||
                why.contains("timeout") || why.contains("Unable to resolve host")
            ) {
                "连不上服务器\n源站被拦或域名解析不通。可以点下面刷新，或换个采集源再试"
            } else {
                "加载失败\n" + why.ifEmpty { "网络错误" }.take(120) + "\n点下面刷新"
            }
            tip(if (why.isEmpty()) "加载失败，点这行字可刷新" else "加载失败：" + why.take(120))
            if (pg > 1) {
                // 翻页失败：列表还在，底下那行给个能点的重试入口
                hideState()
                showFooter("更多没加载出来，点这里重试")
            } else if (items.isEmpty()) {
                // 列表本来就空：把失败原因摆到屏幕中间，别让用户对着一片空白猜
                showState(friendly, false, true)
            } else {
                // 有缓存/旧数据顶着，界面不至于空，只提示这次刷新没成功
                hideState()
                tip("刷新没成功，先显示上次的内容；点这行字可重试")
            }
            return
        }
        reloadLeft = 4
        page = res.page
        pageCount = res.pageCount
        if (pg == 1) {
            items.clear()
            items.addAll(res.items)
            ensureDramaAdapter()
            dramaAdapter?.notifyDataSetChanged()
        } else {
            // 翻页只在末尾追加。不能 notifyDataSetChanged：它会让 RecyclerView 把所有卡片
            // 重新 bind、子 view 重建，遥控器停在的那张卡焦点就没了，得从头再按下来才能接着翻。
            val start = items.size
            if (res.items.isNotEmpty()) {
                items.addAll(res.items)
                ensureDramaAdapter()
                dramaAdapter?.notifyItemRangeInserted(start, res.items.size)
            } else {
                ensureDramaAdapter()
            }
        }
        // 只缓「全部」的第一页：分类页和搜索结果不带缓存，免得下次进错内容
        if (pg == 1 && curTid.isEmpty() && keyword.isEmpty()) {
            store.saveHomeCache(curApi, Api.dumpList(res))
        }
        if (pagesEnded()) {
            // 到底了要明说：不然上滑几下没动静，用户会以为内容断了
            if (items.isNotEmpty()) showFooter("已经到底了 · 共 " + items.size + " 部")
        } else if (pg > 1) {
            hideFooter()
        }
        if (items.isEmpty()) {
            val msg = if (keyword.isNotEmpty()) {
                "这个源里没搜到「$keyword」\n换个关键词，或换个采集源"
            } else {
                "这个源暂时没有内容\n可以点下面刷新，或换个采集源再试"
            }
            showState(msg, false, true)
        } else {
            hideState()
            hideTip()
            if (pg == 1) focusDramas()
        }
    }

    /** 当前页已经是最后一页（或接口说总共就 1 页） */
    private fun pagesEnded(): Boolean = page >= pageCount

    /** 状态层：spinner = 转圈，retry = 显示「刷新」按钮 */
    private fun showState(msg: String, spinner: Boolean, retry: Boolean) {
        if (!::layState.isInitialized) return
        layState.visibility = if (msg.isEmpty()) View.GONE else View.VISIBLE
        pbHome.visibility = if (spinner) View.VISIBLE else View.GONE
        tvState.text = msg
        btnStateRetry.visibility = if (retry) View.VISIBLE else View.GONE
    }

    private fun hideState() {
        if (!::layState.isInitialized) return
        layState.visibility = View.GONE
    }

    private fun showFooter(msg: String) {
        if (!::tvFooter.isInitialized) return
        tvFooter.text = msg
        tvFooter.visibility = View.VISIBLE
    }

    private fun hideFooter() {
        if (!::tvFooter.isInitialized) return
        tvFooter.visibility = View.GONE
    }

    /** 首页没加载出来时的弹窗：只留一个刷新入口，别叠一堆 */
    private fun showRetryDialog(why: String) {
        if (isFinishing) return
        if (retryDlg?.isShowing == true) return
        val detail = why.ifEmpty { "网络错误" }.take(220)
        val dlg = Dialogs.list(
            this,
            "没加载出来：" + detail,
            listOf("刷新重试"),
            -1,
            "取消",
            onPick = { _ ->
                retryDlg = null
                reloadLeft = 4
                page = 1
                load(1)
            }
        )
        retryDlg = dlg
        dlg.setOnDismissListener { retryDlg = null }
    }

    /**
     * 苹果 CMS 的分类是两级：type_pid=0 的是父类（电影片 / 连续剧…），
     * 数据全挂在子类上。实测 t=1（电影片）恒返回 0 条，t=6（动作片）才有内容，
     * 所以条上只放子类，父类不显示。
     */
    private fun renderCats(cats: List<Api.Cat>) {
        val leaves = if (cats.any { it.pid.isNotEmpty() && it.pid != "0" }) {
            cats.filter { it.pid.isNotEmpty() && it.pid != "0" }
        } else {
            cats
        }
        // 即使一个子类都没取到，也要留着「全部」——分类条不能整个消失
        val list = ArrayList<Api.Cat>(leaves.size + 1)
        list.add(Api.Cat("", "0", "全部"))
        list.addAll(leaves)
        val adapter = CatAdapter(list, curTid) { c ->
            curTid = c.id
            keyword = ""          // 切分类清关键词，跟手机版一致的互斥规则
            catAdapter?.setSelected(c.id)
            // 选中的分类滚到可见位置：条上分类多的时候，点完看不出来选到哪了
            val idx = list.indexOfFirst { it.id == c.id }
            if (idx >= 0) rvCats.scrollToPosition(idx)
            load(1)
        }
        catAdapter = adapter
        rvCats.adapter = adapter
    }

    private fun ensureDramaAdapter() {
        val cur = dramaAdapter
        if (cur == null || cur.api != curApi) {
            val adapter = DramaAdapter(items, curApi) { d ->
                // 列表接口已经带回了播放地址，进选集页不用再请求一次
                DetailCache.put(d.id, d.lines)
                val i = Intent(this, EpisodesActivity::class.java)
                i.putExtra("api", curApi)
                i.putExtra("ids", d.id)
                i.putExtra("title", d.name)
                i.putExtra("pic", d.pic)
                startActivity(i)
            }
            adapter.onNearEnd = { if (page < pageCount && !loading) load(page + 1) }
            dramaAdapter = adapter
            rvDramas.adapter = adapter
        }
    }

    private fun focusDramas() {
        rvDramas.post {
            val count = rvDramas.adapter?.itemCount ?: 0
            if (count > 0) rvDramas.requestFocus()
        }
    }

    private fun showSourcePicker() {
        if (sources.isEmpty()) {
            tip("还没有采集源，点「采集源」去添加")
            return
        }
        Dialogs.list(
            this,
            "选择采集源",
            sources.map { it.name },
            -1,
            "取消",
            onPick = { which -> sources.getOrNull(which)?.let { switchTo(it) } }
        )
    }

    private fun openSettings() {
        startActivityForResult(Intent(this, SettingsActivity::class.java), REQ_SETTINGS)
    }

    private fun openShelf(mode: String) {
        val i = Intent(this, ShelfActivity::class.java)
        i.putExtra("mode", mode)
        startActivity(i)
    }

    private fun openDownloads() {
        startActivity(Intent(this, DownloadActivity::class.java))
    }

    /** 底栏「下载」上带一个在跑的数量，回到首页也能看到还有几集在下 */
    override fun onResume() {
        super.onResume()
        // 手动切了界面模式（TV / 手机 / 自动），回首页立刻按新版式重建，不然还停在旧布局
        if (appliedPhone != UiMode.isPhoneNow(this)) {
            applyOrientation()   // 方向也一起改过来，manifest 声明了 configChanges 不会二次重建
            recreate()
            return
        }
        if (::btnDownEntry.isInitialized) {
            val n = TvDown.running()
            btnDownEntry.text = if (n > 0) "下载 (" + n + ")" else "下载"
        }
        // 设置里换了源：按新源整体重载；只是新增 / 删除了源：把「换源」列表对齐，不重载
        val want = store.currentUrl
        if (curApi.isEmpty() || want != curApi) {
            start()
        } else {
            val latest = buildSources()
            if (latest.map { it.url } != sources.map { it.url }) sources = latest
        }
    }

    private fun openSearch() {
        val i = Intent(this, SearchActivity::class.java)
        i.putExtra("keyword", keyword)
        i.putExtra("api", curApi)   // 搜索结果页沿用当前这个采集源
        @Suppress("DEPRECATION")
        startActivityForResult(i, REQ_SEARCH)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_SETTINGS && resultCode == RESULT_OK) {
            val uiChanged = data?.getBooleanExtra("ui", false) ?: false
            if (uiChanged) {
                // 界面模式变了：交给 onResume 统一检测重建，这里只负责不再往下走
                return
            }
            return
        }
        if (requestCode == REQ_SEARCH && resultCode == RESULT_OK) {
            val kw = data?.getStringExtra("keyword").orEmpty().trim()
            if (kw.isNotEmpty()) {
                keyword = kw
                curTid = ""                       // 搜索取消分类
                catAdapter?.setSelected("")
                page = 1
                load(1)
            }
        }
    }

    override fun onDestroy() {
        Http.onDnsSwitched = null
        super.onDestroy()
    }

    private fun tip(msg: String) {
        tvTip.visibility = View.VISIBLE
        tvTip.text = msg
    }

    private fun hideTip() {
        tvTip.visibility = View.INVISIBLE
        tvTip.text = ""
    }

    companion object {
        private const val REQ_SEARCH = 1001
        private const val REQ_SETTINGS = 1002
    }
}
